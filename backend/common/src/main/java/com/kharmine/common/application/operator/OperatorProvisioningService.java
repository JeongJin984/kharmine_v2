package com.kharmine.common.application.operator;

import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.identity.PasswordHasher;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.OperatorAccount;
import com.kharmine.common.domain.identity.PasswordPolicy;
import com.kharmine.common.domain.identity.TokenPurpose;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영자 계정을 만드는 유일한 경로 (admin SPEC A9, ADR 0039). 회원 계정({@code AccountProvisioningService})과 표가 다르다.
 * 운영자는 일회용 링크로 자기 비밀번호를 정한다. 만든 사람은 비밀번호를 알 수 없다. HTTP로 직접 노출하지 않는다
 * (권한·사유·감사는 {@code IamAdminService}가 맡는다).
 *
 * <p>비밀번호를 받아 바로 활성 계정을 만드는 {@link #ensureActiveOperator}는 로컬 관리자에만 쓴다.
 */
@Service
public class OperatorProvisioningService {

    public static final int NAME_MAX_LENGTH = 60;

    /** 새로 만든(또는 링크를 다시 발급한) 운영자와 일회용 토큰 원문. 원문은 이 응답에만 있다. */
    public record Invited(UUID operatorId, String token, boolean created) {
    }

    public record Provisioned(UUID operatorId, boolean created) {
    }

    private final OperatorAccountStore operators;
    private final OperatorSessionStore sessions;
    private final IamStore iam;
    private final PasswordHasher hasher;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    public OperatorProvisioningService(
            OperatorAccountStore operators, OperatorSessionStore sessions, IamStore iam, PasswordHasher hasher,
            AuditLog audit, Ids ids, Clock clock, TransactionTemplate tx) {
        this.operators = operators;
        this.sessions = sessions;
        this.iam = iam;
        this.hasher = hasher;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
    }

    /** 비밀번호가 아직 없는 운영자 계정을 만들고 비밀번호 설정 토큰을 돌려준다. 그룹에는 넣지 않는다. */
    @Transactional
    public Invited createPending(String rawEmail, String rawName) {
        EmailAddress email = EmailAddress.parse(rawEmail);
        String name = name(rawName);
        if (operators.findByEmailNormalized(email.normalized()).isPresent()) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "이미 등록된 운영자 이메일입니다.", Map.of("field", "email"));
        }
        OperatorAccount operator = operators.insert(
                ids.next(), email, null, name, AccountStatus.PENDING_VERIFICATION, clock.instant());
        return new Invited(operator.id(), issueToken(operator.id()), true);
    }

    /** 비밀번호 설정 링크를 새로 낸다. 앞서 낸 링크는 못 쓰게 된다. 비밀번호를 잊었을 때도 이 경로다. */
    @Transactional
    public String issuePasswordLink(UUID operatorId) {
        OperatorAccount operator = operators.findById(operatorId)
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
        if (operator.status() != AccountStatus.ACTIVE && operator.status() != AccountStatus.PENDING_VERIFICATION) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "활성 계정이나 비밀번호 설정 전인 계정에만 링크를 낼 수 있습니다.");
        }
        return issueToken(operator.id());
    }

    /**
     * 최초 관리자 (admin SPEC A9). 권한을 관리할 수 있는 활성 운영자가 한 명도 없을 때만 동작한다.
     * 같은 이메일로 다시 실행하면 링크만 새로 낸다(첫 링크를 잃어버렸을 때).
     */
    @Transactional
    public Invited inviteFirstOperator(String rawEmail, String rawName) {
        iam.lockGuard();
        if (iam.countActiveIamManagers() > 0) {
            throw new DomainException(
                    ErrorCode.FORBIDDEN, "이미 관리자가 있습니다. 운영자 계정은 어드민 화면에서 만들어 주세요.");
        }
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<OperatorAccount> existing = operators.findByEmailNormalized(email.normalized());
        OperatorAccount operator = existing.isPresent()
                ? existing.get()
                : operators.insert(
                        ids.next(), email, null, name(rawName), AccountStatus.PENDING_VERIFICATION, clock.instant());
        addToOperatorsGroup(operator.id());
        return new Invited(operator.id(), issuePasswordLink(operator.id()), existing.isEmpty());
    }

    /**
     * 로컬 전용. 같은 이메일의 운영자가 이미 있으면 그대로 두고(비밀번호·이름을 바꾸지 않는다) 관리자 그룹에만 넣는다.
     */
    @Transactional
    public Provisioned ensureActiveOperator(String rawEmail, String rawName, String password) {
        iam.lockGuard();
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<OperatorAccount> existing = operators.findByEmailNormalized(email.normalized());
        OperatorAccount operator;
        if (existing.isEmpty()) {
            PasswordPolicy.validate(password);
            operator = operators.insert(
                    ids.next(), email, hasher.hash(password), name(rawName), AccountStatus.ACTIVE, clock.instant());
        } else {
            operator = existing.get();
        }
        addToOperatorsGroup(operator.id());
        return new Provisioned(operator.id(), existing.isEmpty());
    }

    /**
     * 일회용 링크로 운영자 비밀번호를 정한다. 첫 비밀번호면 계정이 활성화된다. 성공하면 그 운영자의 세션을 모두 끊는다.
     * 비밀번호 계산은 트랜잭션 밖에서 한다.
     */
    public void setPassword(String token, String newPassword) {
        PasswordPolicy.validate(newPassword);
        String newHash = hasher.hash(newPassword);
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            var row = operators.findTokenByHashForUpdate(OneTimeTokens.hash(token == null ? "" : token))
                    .filter(t -> t.consumedAt() == null && t.expiresAt().isAfter(now))
                    .orElseThrow(OperatorProvisioningService::tokenInvalid);
            OperatorAccount operator = operators.findById(row.operatorId())
                    .filter(account -> account.status() == AccountStatus.ACTIVE
                            || account.status() == AccountStatus.PENDING_VERIFICATION)
                    .orElseThrow(OperatorProvisioningService::tokenInvalid);
            operators.markTokenConsumed(row.id(), now);
            operators.consumeAllUnusedTokens(operator.id(), now);
            operators.changePasswordHash(operator.id(), newHash, now);
            if (operator.status() == AccountStatus.PENDING_VERIFICATION) {
                operators.changeStatus(operator.id(), AccountStatus.ACTIVE, now);
            }
            sessions.terminateAllOfOperator(operator.id(), null);
        });
    }

    private String issueToken(UUID operatorId) {
        Instant now = clock.instant();
        operators.consumeAllUnusedTokens(operatorId, now);
        String token = OneTimeTokens.newToken();
        operators.insertToken(ids.next(), operatorId, OneTimeTokens.hash(token),
                now.plus(TokenPurpose.PASSWORD_RESET.lifetime()), now);
        return token;
    }

    private void addToOperatorsGroup(UUID operatorId) {
        var group = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow();
        if (iam.addOperatorMember(group.id(), operatorId, clock.instant())) {
            audit.success(null, "IAM_BOOTSTRAP_OPERATOR", "OPERATOR", operatorId.toString(),
                    "최초 관리자 지정(초기화 절차)", null, null, Map.of("group", group.code()));
        }
    }

    private static String name(String rawName) {
        String clean = rawName == null ? "" : rawName.strip();
        if (clean.isEmpty() || clean.length() > NAME_MAX_LENGTH) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "이름은 1~" + NAME_MAX_LENGTH + "자로 입력해 주세요.", Map.of("field", "name"));
        }
        return clean;
    }

    private static DomainException tokenInvalid() {
        return new DomainException(
                ErrorCode.TOKEN_INVALID, "링크가 만료되었거나 이미 사용되었습니다. 관리자에게 새 링크를 요청해 주세요.");
    }
}
