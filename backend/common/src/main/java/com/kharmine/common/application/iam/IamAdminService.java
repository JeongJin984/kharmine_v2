package com.kharmine.common.application.iam;

import com.kharmine.common.application.admin.OperatorGuard;
import com.kharmine.common.application.iam.IamStore.GroupRef;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.MfaStore;
import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.application.identity.SessionStore;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.operator.OperatorAccountStore;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.operator.OperatorSessionStore;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.OperatorAccount;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자가 하는 계정·권한 변경 (admin SPEC A2·A3, ADR 0039). 모든 변경은 사유가 필수이고 감사 로그를 남긴다.
 * 작업자는 항상 운영자 계정이다. 대상은 회원 계정(정지·계정 만들기·링크·세션)이거나 운영자 계정(만들기·링크·정지·
 * 그룹 소속·2단계 인증 초기화)이다. 두 계정은 표가 달라 서로 섞이지 않는다.
 *
 * <p>운영자 권한에 영향을 주는 트랜잭션은 맨 먼저 {@code iam_guard}를 잠근 뒤 권한을 다시 읽는다. 그래야 두 관리자가
 * 동시에 서로를 지워도 뒤 트랜잭션이 앞 트랜잭션의 결과를 보고 판단한다 (INV-18).
 */
@Service
public class IamAdminService {

    public record OperatorDetail(OperatorAccountStore.OperatorRow operator, Set<String> permissions) {
    }

    private final IamStore iam;
    private final UserAccountStore users;
    private final OperatorAccountStore operators;
    private final SessionStore sessions;
    private final OperatorSessionStore operatorSessions;
    private final MfaStore mfa;
    private final AuditLog audit;
    private final OperatorGuard guard;
    private final AccountProvisioningService provisioning;
    private final OperatorProvisioningService operatorProvisioning;
    private final Clock clock;

    public IamAdminService(
            IamStore iam, UserAccountStore users, OperatorAccountStore operators, SessionStore sessions,
            OperatorSessionStore operatorSessions, MfaStore mfa, AuditLog audit, OperatorGuard guard,
            AccountProvisioningService provisioning, OperatorProvisioningService operatorProvisioning, Clock clock) {
        this.iam = iam;
        this.users = users;
        this.operators = operators;
        this.sessions = sessions;
        this.operatorSessions = operatorSessions;
        this.mfa = mfa;
        this.audit = audit;
        this.guard = guard;
        this.provisioning = provisioning;
        this.operatorProvisioning = operatorProvisioning;
        this.clock = clock;
    }

    // --- 회원 계정 ---

    @Transactional
    public void suspendUser(UUID actorId, UUID userId, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.USER_SUSPEND);
        UserAccount user = requireExistingUser(userId);
        if (user.status() != AccountStatus.ACTIVE) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "활성 상태인 계정만 정지할 수 있습니다.");
        }
        users.changeStatus(userId, AccountStatus.SUSPENDED);
        // 기존 세션을 끊는다. 끊기지 않은 세션이 있더라도 매 요청 상태 확인으로 거부된다 (AUTH-06).
        sessions.terminateAllOfUser(userId, null);
        audit.operatorSuccess(actorId, "USER_SUSPEND", "USER", userId.toString(), why, requestId,
                Map.of("accountStatus", AccountStatus.ACTIVE.name()),
                Map.of("accountStatus", AccountStatus.SUSPENDED.name()));
    }

    @Transactional
    public void unsuspendUser(UUID actorId, UUID userId, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.USER_SUSPEND);
        UserAccount user = requireExistingUser(userId);
        if (user.status() != AccountStatus.SUSPENDED) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "정지된 계정만 해제할 수 있습니다.");
        }
        users.changeStatus(userId, AccountStatus.ACTIVE);
        audit.operatorSuccess(actorId, "USER_UNSUSPEND", "USER", userId.toString(), why, requestId,
                Map.of("accountStatus", AccountStatus.SUSPENDED.name()),
                Map.of("accountStatus", AccountStatus.ACTIVE.name()));
    }

    /**
     * 회원 계정 만들기 (AUTH-01, admin SPEC A3, ADR 0036). 가입 화면이 없으므로 회원 계정은 여기서만 생긴다.
     * 돌려주는 토큰은 비밀번호 설정 링크에 넣어 한 번만 보여 준다. 감사 로그에는 토큰도 이메일도 남기지 않는다.
     */
    @Transactional
    public AccountProvisioningService.Invited createUser(
            UUID actorId, String email, String nickname, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        AccountProvisioningService.Invited invited = provisioning.createPendingUser(email, nickname);
        audit.operatorSuccess(actorId, "USER_CREATE", "USER", invited.userId().toString(), why, requestId,
                null, Map.of("accountStatus", AccountStatus.PENDING_VERIFICATION.name()));
        return invited;
    }

    /** 회원의 비밀번호 설정 링크를 새로 낸다. 비밀번호를 잊은 회원도 이 경로다. 앞서 낸 링크는 못 쓰게 된다. */
    @Transactional
    public String issuePasswordLink(UUID actorId, UUID userId, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        UserAccount user = requireExistingUser(userId);
        String token = provisioning.issuePasswordLink(userId);
        audit.operatorSuccess(actorId, "USER_PASSWORD_LINK_ISSUE", "USER", userId.toString(), why, requestId,
                null, Map.of("accountStatus", user.status().name()));
        return token;
    }

    /** 회원 세션 종료. */
    @Transactional
    public void revokeSession(UUID actorId, UUID sessionManagementId, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.SESSION_REVOKE_ANY);
        SessionActivity session =
                sessions.findByManagementId(sessionManagementId).orElseThrow(IamAdminService::notFound);
        sessions.terminateByFrameworkRef(session.frameworkSessionRef());
        audit.operatorSuccess(actorId, "SESSION_REVOKE", "SESSION", sessionManagementId.toString(), why, requestId,
                null, Map.of("userId", session.userId().toString()));
    }

    // --- 운영자 계정 ---

    @Transactional(readOnly = true)
    public List<OperatorAccountStore.OperatorRow> operators() {
        return operators.list();
    }

    @Transactional(readOnly = true)
    public OperatorDetail operator(UUID operatorId) {
        return new OperatorDetail(
                operators.row(operatorId).orElseThrow(IamAdminService::notFound),
                new TreeSet<>(iam.permissionsOfOperator(operatorId)));
    }

    /**
     * 운영자 계정 만들기 (admin SPEC A9, ADR 0039). 만든 직후에는 어떤 그룹에도 속하지 않아 권한이 없다.
     * 권한은 그룹 화면에서 준다. 돌려주는 토큰은 비밀번호 설정 링크에 넣어 한 번만 보여 준다.
     */
    @Transactional
    public OperatorProvisioningService.Invited createOperator(
            UUID actorId, String email, String name, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        OperatorProvisioningService.Invited invited = operatorProvisioning.createPending(email, name);
        audit.operatorSuccess(actorId, "OPERATOR_CREATE", "OPERATOR", invited.operatorId().toString(), why,
                requestId, null, Map.of("accountStatus", AccountStatus.PENDING_VERIFICATION.name()));
        return invited;
    }

    @Transactional
    public String issueOperatorPasswordLink(UUID actorId, UUID operatorId, String reason, String requestId) {
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        OperatorAccount operator = requireExistingOperator(operatorId);
        String token = operatorProvisioning.issuePasswordLink(operatorId);
        audit.operatorSuccess(actorId, "OPERATOR_PASSWORD_LINK_ISSUE", "OPERATOR", operatorId.toString(), why,
                requestId, null, Map.of("accountStatus", operator.status().name()));
        return token;
    }

    @Transactional
    public void suspendOperator(UUID actorId, UUID operatorId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        if (actorId.equals(operatorId)) {
            throw new DomainException(ErrorCode.FORBIDDEN, "본인 계정은 정지할 수 없습니다.");
        }
        OperatorAccount operator = requireExistingOperator(operatorId);
        if (operator.status() != AccountStatus.ACTIVE) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "활성 상태인 계정만 정지할 수 있습니다.");
        }
        operators.changeStatus(operatorId, AccountStatus.SUSPENDED, clock.instant());
        requireAnIamManagerRemains();
        operatorSessions.terminateAllOfOperator(operatorId, null);
        audit.operatorSuccess(actorId, "OPERATOR_SUSPEND", "OPERATOR", operatorId.toString(), why, requestId,
                Map.of("accountStatus", AccountStatus.ACTIVE.name()),
                Map.of("accountStatus", AccountStatus.SUSPENDED.name()));
    }

    @Transactional
    public void unsuspendOperator(UUID actorId, UUID operatorId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        OperatorAccount operator = requireExistingOperator(operatorId);
        if (operator.status() != AccountStatus.SUSPENDED) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "정지된 계정만 해제할 수 있습니다.");
        }
        operators.changeStatus(operatorId, AccountStatus.ACTIVE, clock.instant());
        audit.operatorSuccess(actorId, "OPERATOR_UNSUSPEND", "OPERATOR", operatorId.toString(), why, requestId,
                Map.of("accountStatus", AccountStatus.SUSPENDED.name()),
                Map.of("accountStatus", AccountStatus.ACTIVE.name()));
    }

    /** 운영자를 운영 그룹에 넣는다. 회원 그룹에는 넣을 수 없다. */
    @Transactional
    public void addGroupMember(UUID actorId, UUID groupId, UUID operatorId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        Set<String> actorPermissions = guard.require(actorId, Permissions.IAM_MANAGE);
        GroupRef group = iam.findGroupById(groupId).orElseThrow(IamAdminService::notFound);
        if (Permissions.GROUP_MEMBERS.equals(group.code())) {
            throw new DomainException(ErrorCode.FORBIDDEN, "회원 그룹에는 운영자를 넣을 수 없습니다.");
        }
        requireExistingOperator(operatorId);
        // 작업자가 갖지 않은 권한은 남에게도 자신에게도 줄 수 없다 (A2).
        Set<String> granted = iam.permissionsOfGroup(group.id());
        if (!actorPermissions.containsAll(granted)) {
            audit.operatorDenied(actorId, "IAM_GROUP_MEMBER_ADD", "OPERATOR", operatorId.toString(), why, requestId);
            throw new DomainException(ErrorCode.FORBIDDEN, "본인에게 없는 권한은 줄 수 없습니다.");
        }
        Set<String> before = iam.permissionsOfOperator(operatorId);
        if (!iam.addOperatorMember(group.id(), operatorId, clock.instant())) {
            return;
        }
        audit.operatorSuccess(actorId, "IAM_GROUP_MEMBER_ADD", "OPERATOR", operatorId.toString(), why, requestId,
                Map.of("permissions", sorted(before)),
                Map.of("permissions", sorted(iam.permissionsOfOperator(operatorId)), "group", group.code()));
    }

    @Transactional
    public void removeGroupMember(UUID actorId, UUID groupId, UUID operatorId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        GroupRef group = iam.findGroupById(groupId).orElseThrow(IamAdminService::notFound);
        Set<String> before = iam.permissionsOfOperator(operatorId);
        if (!iam.removeOperatorMember(group.id(), operatorId)) {
            return;
        }
        requireAnIamManagerRemains();
        audit.operatorSuccess(actorId, "IAM_GROUP_MEMBER_REMOVE", "OPERATOR", operatorId.toString(), why, requestId,
                Map.of("permissions", sorted(before), "group", group.code()),
                Map.of("permissions", sorted(iam.permissionsOfOperator(operatorId))));
    }

    /** 휴대폰과 복구 코드를 모두 잃은 운영자의 2단계 인증을 지운다. 그 운영자는 다음 로그인에서 새로 등록한다 (ADR 0018). */
    @Transactional
    public void resetMfa(UUID actorId, UUID operatorId, String reason, String requestId) {
        iam.lockGuard();
        String why = requireReason(reason);
        guard.require(actorId, Permissions.IAM_MANAGE);
        if (actorId.equals(operatorId)) {
            throw new DomainException(ErrorCode.FORBIDDEN, "본인의 2단계 인증은 초기화할 수 없습니다. 다시 등록해 주세요.");
        }
        requireExistingOperator(operatorId);
        if (!mfa.delete(operatorId)) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "2단계 인증이 등록되지 않은 운영자입니다.");
        }
        operatorSessions.terminateAllOfOperator(operatorId, null);
        audit.operatorSuccess(actorId, "MFA_RESET", "OPERATOR", operatorId.toString(), why, requestId,
                Map.of("mfaEnrolled", true), Map.of("mfaEnrolled", false));
    }

    private UserAccount requireExistingUser(UUID userId) {
        return users.findById(userId).orElseThrow(IamAdminService::notFound);
    }

    private OperatorAccount requireExistingOperator(UUID operatorId) {
        return operators.findById(operatorId).orElseThrow(IamAdminService::notFound);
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

    private static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
