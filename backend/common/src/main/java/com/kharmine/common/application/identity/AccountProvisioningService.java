package com.kharmine.common.application.identity;

import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.Nickname;
import com.kharmine.common.domain.identity.PasswordPolicy;
import com.kharmine.common.domain.identity.TokenPurpose;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 계정을 만드는 유일한 경로 (AUTH-01, ADR 0036). 가입 화면은 없다. 운영자가 어드민에서 만들고, 사용자는
 * 일회용 링크로 자기 비밀번호를 정한다. 운영자는 비밀번호를 알 수 없다. HTTP로 직접 노출하지 않는다
 * (권한·사유·감사는 {@code IamAdminService}가 맡는다).
 *
 * <p>비밀번호를 받아 바로 활성 계정을 만드는 {@link #ensureActiveUser}는 로컬 데모 데이터와 로컬 관리자에만 쓴다.
 */
@Service
public class AccountProvisioningService {

    public record Provisioned(UUID userId, boolean created) {
    }

    /** 새로 만든(또는 링크를 다시 발급한) 계정과 일회용 토큰 원문. 원문은 이 응답에만 있다. */
    public record Invited(UUID userId, String token, boolean created) {
    }

    private final UserAccountStore users;
    private final VerificationTokenStore tokens;
    private final IamStore iam;
    private final PasswordHasher hasher;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public AccountProvisioningService(
            UserAccountStore users, VerificationTokenStore tokens, IamStore iam, PasswordHasher hasher,
            AuditLog audit, Ids ids, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.iam = iam;
        this.hasher = hasher;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * 비밀번호가 아직 없는 계정을 만들고 비밀번호 설정 토큰을 돌려준다. 계정은 비밀번호를 정할 때 활성화된다.
     * 이메일이나 닉네임이 이미 있으면 거부한다(운영자 화면이므로 있다는 사실을 숨기지 않는다).
     */
    @Transactional
    public Invited createPendingUser(String rawEmail, String rawNickname) {
        EmailAddress email = EmailAddress.parse(rawEmail);
        Nickname nickname = Nickname.parse(rawNickname);
        if (users.findByEmailNormalized(email.normalized()).isPresent()) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "이미 등록된 이메일입니다.");
        }
        if (users.existsByNicknameNormalized(nickname.normalized())) {
            throw new DomainException(ErrorCode.NICKNAME_CONFLICT, "이미 사용 중인 닉네임입니다.");
        }
        UserAccount user = insertWithoutPassword(email, nickname);
        return new Invited(user.id(), issueToken(user.id()), true);
    }

    /** 비밀번호 설정 링크를 새로 낸다. 앞서 낸 링크는 못 쓰게 된다. 비밀번호를 잊었을 때도 이 경로다. */
    @Transactional
    public String issuePasswordLink(UUID userId) {
        UserAccount user = users.findById(userId)
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
        if (user.status() != AccountStatus.ACTIVE && user.status() != AccountStatus.PENDING_VERIFICATION) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "활성 계정이나 비밀번호 설정 전인 계정에만 링크를 낼 수 있습니다.");
        }
        return issueToken(user.id());
    }

    /**
     * 최초 관리자 (admin SPEC A9). 권한을 관리할 수 있는 활성 관리자가 한 명도 없을 때만 동작한다.
     * 같은 이메일로 다시 실행하면 링크만 새로 낸다(첫 링크를 잃어버렸을 때).
     */
    @Transactional
    public Invited inviteFirstOperator(String rawEmail, String rawNickname) {
        iam.lockGuard();
        if (iam.countActiveIamManagers() > 0) {
            throw new DomainException(
                    ErrorCode.FORBIDDEN, "이미 관리자가 있습니다. 계정은 어드민 화면에서 만들어 주세요.");
        }
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<UserAccount> existing = users.findByEmailNormalized(email.normalized());
        UserAccount user = existing.isPresent()
                ? existing.get()
                : insertWithoutPassword(email, Nickname.parse(rawNickname));
        addToOperators(user.id());
        return new Invited(user.id(), issuePasswordLink(user.id()), existing.isEmpty());
    }

    /**
     * 로컬 전용. 같은 이메일이 이미 있으면 그대로 두고(비밀번호·닉네임을 바꾸지 않는다) 그 계정을 돌려준다.
     * {@code operator}면 관리자 그룹에도 넣는다.
     */
    @Transactional
    public Provisioned ensureActiveUser(String rawEmail, String rawNickname, String password, boolean operator) {
        iam.lockGuard();
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<UserAccount> existing = users.findByEmailNormalized(email.normalized());
        UserAccount user;
        boolean created = existing.isEmpty();
        if (created) {
            PasswordPolicy.validate(password);
            user = users.insert(
                    ids.next(), email, hasher.hash(password), Nickname.parse(rawNickname), AccountStatus.ACTIVE);
            iam.addMember(iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow().id(), user.id(),
                    clock.instant());
        } else {
            user = existing.get();
        }
        if (operator) {
            addToOperators(user.id());
        }
        return new Provisioned(user.id(), created);
    }

    private UserAccount insertWithoutPassword(EmailAddress email, Nickname nickname) {
        // 아무도 모르는 무작위 값의 해시를 넣는다. 링크로 비밀번호를 정하기 전에는 로그인할 수 없다.
        UserAccount user = users.insert(
                ids.next(), email, hasher.hash(OneTimeTokens.newToken()), nickname,
                AccountStatus.PENDING_VERIFICATION);
        iam.addMember(iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow().id(), user.id(), clock.instant());
        return user;
    }

    private String issueToken(UUID userId) {
        Instant now = clock.instant();
        tokens.consumeAllUnused(userId, TokenPurpose.PASSWORD_RESET, now);
        String token = OneTimeTokens.newToken();
        tokens.insert(ids.next(), userId, TokenPurpose.PASSWORD_RESET, OneTimeTokens.hash(token),
                now.plus(TokenPurpose.PASSWORD_RESET.lifetime()), now);
        return token;
    }

    private void addToOperators(UUID userId) {
        var operators = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow();
        if (iam.addMember(operators.id(), userId, clock.instant())) {
            users.bumpAuthorizationVersion(userId);
            audit.success(null, "IAM_BOOTSTRAP_OPERATOR", "USER", userId.toString(),
                    "최초 관리자 지정(초기화 절차)", null, null, Map.of("group", operators.code()));
        }
    }
}
