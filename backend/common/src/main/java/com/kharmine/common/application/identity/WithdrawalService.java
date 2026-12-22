package com.kharmine.common.application.identity;

import com.kharmine.common.application.community.BadgeStore;
import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴 (AUTH-07, AT-60, ADR 0015).
 *
 * <ul>
 *   <li>{@link #request}: 상태를 WITHDRAWAL_PENDING으로 바꾸고 세션·라벨을 바로 없앤 뒤 삭제 작업을 같은 트랜잭션에 저장한다.</li>
 *   <li>{@link #erase}: worker가 부른다. 금융 기록을 지우고 뼈대 행만 남긴 뒤 WITHDRAWN으로 바꾼다. 한 트랜잭션이므로
 *       WITHDRAWN이면 전부 지워진 것이고, 실패하면 아무것도 지워지지 않은 상태에서 다시 시작한다.</li>
 * </ul>
 */
@Service
public class WithdrawalService {

    /** 삭제 범위 규칙의 버전. 범위를 바꾸면 올린다(ADR 0015). */
    public static final String POLICY_VERSION = "2026-12-22";
    public static final String ROUTE = "/me/withdrawal-requests";

    public interface Store {

        void insertRequest(UUID id, UUID userId, String policyVersion, UUID jobRequestId, Instant now);

        Optional<RequestRow> findRequest(UUID id);

        /** 사용자 행을 잠그고 지금 상태를 읽는다(SELECT … FOR UPDATE). */
        Optional<AccountStatus> lockUser(UUID userId);

        void markCompleted(UUID userId, Instant now);

        void markFailed(UUID userId, String errorCode);

        /** 금융 기록·리포트·라벨·차단·토큰 행을 지우고, 포트폴리오·계획 버전·스냅샷은 내용을 비운 행만 남긴다. */
        Erased eraseUserData(UUID userId, Instant now);
    }

    public record RequestRow(UUID id, String status, Instant requestedAt, UUID jobRequestId) {
    }

    /** 지운 건수. 감사 로그에 남긴다(내용은 남기지 않는다). */
    public record Erased(int accounts, int transactions, int reports, int skeletonPortfolios, int redactedSnapshots) {
    }

    private final Store store;
    private final UserAccountStore users;
    private final SessionStore sessions;
    private final IamStore iam;
    private final BadgeStore badges;
    private final ReportObjects reportObjects;
    private final JobQueue queue;
    private final Idempotency idempotency;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public WithdrawalService(
            Store store, UserAccountStore users, SessionStore sessions, IamStore iam, BadgeStore badges,
            ReportObjects reportObjects, JobQueue queue, Idempotency idempotency, AuditLog audit, Ids ids, Clock clock) {
        this.store = store;
        this.users = users;
        this.sessions = sessions;
        this.iam = iam;
        this.badges = badges;
        this.reportObjects = reportObjects;
        this.queue = queue;
        this.idempotency = idempotency;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /** 재인증은 호출자(컨트롤러)가 먼저 확인한다. */
    @Transactional
    public RequestRow request(UUID userId, String idempotencyKey, String auditRequestId) {
        // IAM에 영향을 주는 트랜잭션은 항상 guard를 맨 먼저 잠근다(INV-18, 두 관리자의 동시 탈퇴 포함).
        iam.lockGuard();
        UUID id = idempotency.once(
                        userId, "POST", ROUTE, idempotencyKey, OneTimeTokens.sha256Hex(POLICY_VERSION),
                        () -> create(userId, auditRequestId))
                .resourceId();
        return store.findRequest(id).orElseThrow();
    }

    private UUID create(UUID userId, String auditRequestId) {
        UserAccount account = users.findById(userId).orElseThrow(WithdrawalService::notFound);
        if (account.status() != AccountStatus.ACTIVE) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "활성 상태인 계정만 탈퇴할 수 있습니다.");
        }
        boolean iamManager = iam.permissionsOf(userId).contains(Permissions.IAM_MANAGE);
        users.changeStatus(userId, AccountStatus.WITHDRAWAL_PENDING);
        // 관리자가 아닌 사람의 탈퇴는 관리자 수와 무관하다(관리자가 아직 없는 환경에서도 탈퇴할 수 있어야 한다).
        if (iamManager && iam.countActiveIamManagers() == 0) {
            throw new DomainException(
                    ErrorCode.LAST_IAM_ADMIN_REQUIRED, "권한을 관리할 수 있는 관리자가 한 명은 남아 있어야 합니다.");
        }
        sessions.terminateAllOfUser(userId, null);
        // 응답 시점 검사(계정 상태)로도 숨겨지지만, 계산해 둔 결과도 바로 지운다.
        badges.deleteSnapshots(userId);

        Instant now = clock.instant();
        UUID requestId = ids.next();
        UUID jobRequestId = ids.next();
        String parameters = "{\"userId\":\"" + userId + "\"}";
        queue.enqueue(
                new NewRequest(
                        jobRequestId, JobType.ACCOUNT_DELETION, TriggerSource.SYSTEM, ExecutionMode.SPRING_BATCH, null,
                        userId, JobQueue.PRIORITY_BACKGROUND, "{\"maxAttempts\":3}", null, false),
                List.of(new NewTask(ids.next(), "USER", userId.toString(), parameters)),
                now);
        store.insertRequest(requestId, userId, POLICY_VERSION, jobRequestId, now);
        audit.success(userId, "ACCOUNT_WITHDRAWAL_REQUEST", "USER", userId.toString(), null, auditRequestId,
                Map.of("accountStatus", AccountStatus.ACTIVE.name()),
                Map.of("accountStatus", AccountStatus.WITHDRAWAL_PENDING.name()));
        return requestId;
    }

    /**
     * 삭제를 실행한다. 이미 끝난 사용자면 아무것도 하지 않는다(다시 실행돼도 안전하다).
     *
     * @return 이번 실행에서 지웠으면 true
     */
    @Transactional
    public boolean erase(UUID userId) {
        AccountStatus status = store.lockUser(userId).orElseThrow(WithdrawalService::notFound);
        if (status == AccountStatus.WITHDRAWN) {
            return false;
        }
        if (status != AccountStatus.WITHDRAWAL_PENDING) {
            // 탈퇴를 요청하지 않은 계정의 데이터는 어떤 경로로도 지우지 않는다.
            throw new DomainException(ErrorCode.INVALID_JOB_STATE, "탈퇴 처리 중인 계정이 아닙니다.");
        }
        Instant now = clock.instant();
        reportObjects.scheduleDeletionOfOwner(userId);
        Erased erased = store.eraseUserData(userId, now);
        sessions.terminateAllOfUser(userId, null);
        users.eraseCredentials(userId);
        store.markCompleted(userId, now);
        audit.success(null, "ACCOUNT_WITHDRAWAL_COMPLETE", "USER", userId.toString(), null, null,
                Map.of("accountStatus", AccountStatus.WITHDRAWAL_PENDING.name()),
                Map.of("accountStatus", AccountStatus.WITHDRAWN.name(),
                        "policyVersion", POLICY_VERSION,
                        "deletedAccounts", erased.accounts(),
                        "deletedTransactions", erased.transactions(),
                        "deletedReports", erased.reports(),
                        "skeletonPortfolios", erased.skeletonPortfolios(),
                        "redactedSnapshots", erased.redactedSnapshots()));
        return true;
    }

    /** 실패를 요청 행에 남긴다. 오류 코드만 적고 예외 메시지·데이터는 적지 않는다. */
    @Transactional
    public void recordFailure(UUID userId, String errorCode) {
        store.markFailed(userId, errorCode);
    }

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
