package com.kharmine.common.application.iam;

import com.kharmine.common.application.iam.IamStore.GroupRef;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.MfaStore;
import com.kharmine.common.application.identity.SessionStore;
import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자의 권한·계정 변경 (admin SPEC A2·A3). 모든 변경은 사유가 필수이고 감사 로그를 남긴다.
 *
 * <p>IAM에 영향을 주는 트랜잭션은 맨 먼저 {@code iam_guard}를 잠근 뒤 권한을 다시 읽는다. 그래야 두 관리자가
 * 동시에 서로를 지워도 뒤 트랜잭션이 앞 트랜잭션의 결과를 보고 판단한다 (INV-18).
 */
@Service
public class IamAdminService {

    private final IamStore iam;
    private final UserAccountStore users;
    private final SessionStore sessions;
    private final MfaStore mfa;
    private final AuditLog audit;
    private final AccountProvisioningService provisioning;
    private final Clock clock;

    public IamAdminService(
            IamStore iam, UserAccountStore users, SessionStore sessions, MfaStore mfa, AuditLog audit,
            AccountProvisioningService provisioning, Clock clock) {
        this.iam = iam;
        this.users = users;
        this.sessions = sessions;
        this.mfa = mfa;
        this.audit = audit;
        this.provisioning = provisioning;
        this.clock = clock;
    }

    @Transactional
    public void addGroupMember(UUID actorId, UUID groupId, UUID userId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        Set<String> actorPermissions = requirePermission(actorId, Permissions.IAM_MANAGE);
        GroupRef group = iam.findGroupById(groupId).orElseThrow(IamAdminService::notFound);
        requireExistingUser(userId);

        // 작업자가 갖지 않은 권한은 남에게도 자신에게도 줄 수 없다 (A2).
        Set<String> granted = iam.permissionsOfGroup(group.id());
        if (!actorPermissions.containsAll(granted)) {
            audit.denied(actorId, "IAM_GROUP_MEMBER_ADD", "USER", userId.toString(), why, requestId);
            throw new DomainException(ErrorCode.FORBIDDEN, "본인에게 없는 권한은 줄 수 없습니다.");
        }

        Set<String> before = iam.permissionsOf(userId);
        if (!iam.addMember(group.id(), userId, clock.instant())) {
            return;
        }
        users.bumpAuthorizationVersion(userId);
        audit.success(actorId, "IAM_GROUP_MEMBER_ADD", "USER", userId.toString(), why, requestId,
                Map.of("permissions", sorted(before)),
                Map.of("permissions", sorted(iam.permissionsOf(userId)), "group", group.code()));
    }

    @Transactional
    public void removeGroupMember(UUID actorId, UUID groupId, UUID userId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.IAM_MANAGE);
        GroupRef group = iam.findGroupById(groupId).orElseThrow(IamAdminService::notFound);
        if (Permissions.GROUP_MEMBERS.equals(group.code())) {
            throw new DomainException(ErrorCode.FORBIDDEN, "회원 그룹 소속은 뺄 수 없습니다.");
        }

        Set<String> before = iam.permissionsOf(userId);
        if (!iam.removeMember(group.id(), userId)) {
            return;
        }
        users.bumpAuthorizationVersion(userId);
        requireAnIamManagerRemains();
        audit.success(actorId, "IAM_GROUP_MEMBER_REMOVE", "USER", userId.toString(), why, requestId,
                Map.of("permissions", sorted(before), "group", group.code()),
                Map.of("permissions", sorted(iam.permissionsOf(userId))));
    }

    @Transactional
    public void suspendUser(UUID actorId, UUID userId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.USER_SUSPEND);
        if (actorId.equals(userId)) {
            throw new DomainException(ErrorCode.FORBIDDEN, "본인 계정은 정지할 수 없습니다.");
        }
        UserAccount user = requireExistingUser(userId);
        if (user.status() != AccountStatus.ACTIVE) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "활성 상태인 계정만 정지할 수 있습니다.");
        }
        users.changeStatus(userId, AccountStatus.SUSPENDED);
        requireAnIamManagerRemains();
        // 기존 세션을 끊는다. 끊기지 않은 세션이 있더라도 매 요청 상태 확인으로 거부된다 (AUTH-06).
        sessions.terminateAllOfUser(userId, null);
        audit.success(actorId, "USER_SUSPEND", "USER", userId.toString(), why, requestId,
                Map.of("accountStatus", AccountStatus.ACTIVE.name()),
                Map.of("accountStatus", AccountStatus.SUSPENDED.name()));
    }

    @Transactional
    public void unsuspendUser(UUID actorId, UUID userId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.USER_SUSPEND);
        UserAccount user = requireExistingUser(userId);
        if (user.status() != AccountStatus.SUSPENDED) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "정지된 계정만 해제할 수 있습니다.");
        }
        users.changeStatus(userId, AccountStatus.ACTIVE);
        audit.success(actorId, "USER_UNSUSPEND", "USER", userId.toString(), why, requestId,
                Map.of("accountStatus", AccountStatus.SUSPENDED.name()),
                Map.of("accountStatus", AccountStatus.ACTIVE.name()));
    }

    /** 휴대폰과 복구 코드를 모두 잃은 운영자의 2단계 인증을 지운다. 그 운영자는 다음 로그인에서 새로 등록한다 (ADR 0018). */
    @Transactional
    public void resetMfa(UUID actorId, UUID userId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.IAM_MANAGE);
        if (actorId.equals(userId)) {
            throw new DomainException(ErrorCode.FORBIDDEN, "본인의 2단계 인증은 초기화할 수 없습니다. 다시 등록해 주세요.");
        }
        requireExistingUser(userId);
        if (!mfa.delete(userId)) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "2단계 인증이 등록되지 않은 사용자입니다.");
        }
        sessions.terminateAllOfUser(userId, null);
        audit.success(actorId, "MFA_RESET", "USER", userId.toString(), why, requestId,
                Map.of("mfaEnrolled", true), Map.of("mfaEnrolled", false));
    }

    /**
     * 계정 만들기 (AUTH-01, admin SPEC A3, ADR 0036). 가입 화면이 없으므로 계정은 여기서만 생긴다.
     * 돌려주는 토큰은 비밀번호 설정 링크에 넣어 한 번만 보여 준다. 감사 로그에는 토큰도 이메일도 남기지 않는다.
     */
    @Transactional
    public AccountProvisioningService.Invited createUser(
            UUID actorId, String email, String nickname, String reason, String requestId) {
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.IAM_MANAGE);
        AccountProvisioningService.Invited invited = provisioning.createPendingUser(email, nickname);
        audit.success(actorId, "USER_CREATE", "USER", invited.userId().toString(), why, requestId,
                null, Map.of("accountStatus", AccountStatus.PENDING_VERIFICATION.name()));
        return invited;
    }

    /** 비밀번호 설정 링크를 새로 낸다. 비밀번호를 잊은 사용자도 이 경로다. 앞서 낸 링크는 못 쓰게 된다. */
    @Transactional
    public String issuePasswordLink(UUID actorId, UUID userId, String reason, String requestId) {
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.IAM_MANAGE);
        UserAccount user = requireExistingUser(userId);
        String token = provisioning.issuePasswordLink(userId);
        audit.success(actorId, "USER_PASSWORD_LINK_ISSUE", "USER", userId.toString(), why, requestId,
                null, Map.of("accountStatus", user.status().name()));
        return token;
    }

    @Transactional
    public void revokeSession(UUID actorId, UUID sessionManagementId, String reason, String requestId) {
        String why = requireReason(reason);
        requirePermission(actorId, Permissions.SESSION_REVOKE_ANY);
        SessionActivity session =
                sessions.findByManagementId(sessionManagementId).orElseThrow(IamAdminService::notFound);
        sessions.terminateByFrameworkRef(session.frameworkSessionRef());
        audit.success(actorId, "SESSION_REVOKE", "SESSION", sessionManagementId.toString(), why, requestId,
                null, Map.of("userId", session.userId().toString()));
    }

    private Set<String> requirePermission(UUID actorId, String permission) {
        UserAccount actor = users.findById(actorId)
                .filter(account -> account.status() == AccountStatus.ACTIVE)
                .orElseThrow(IamAdminService::forbidden);
        Set<String> permissions = iam.permissionsOf(actor.id());
        if (!permissions.contains(permission)) {
            throw forbidden();
        }
        return permissions;
    }

    private UserAccount requireExistingUser(UUID userId) {
        return users.findById(userId).orElseThrow(IamAdminService::notFound);
    }

    private void requireAnIamManagerRemains() {
        if (iam.countActiveIamManagers() == 0) {
            throw new DomainException(
                    ErrorCode.LAST_IAM_ADMIN_REQUIRED, "권한을 관리할 수 있는 관리자가 한 명은 남아 있어야 합니다.");
        }
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "사유를 입력해 주세요.");
        }
        return reason.strip();
    }

    private static TreeSet<String> sorted(Set<String> values) {
        return new TreeSet<>(values);
    }

    private static DomainException forbidden() {
        return new DomainException(ErrorCode.FORBIDDEN, "이 기능을 사용할 권한이 없습니다.");
    }

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
