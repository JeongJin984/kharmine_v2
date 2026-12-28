package com.kharmine.common.application.identity;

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
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 가입과 이메일 확인 (AUTH-01·02). 이미 가입된 이메일이어도 응답은 같다(계정 존재 여부 비노출, ADR 0007).
 * 메일은 DB 커밋 뒤에 보내고, 발송 실패는 응답을 바꾸지 않는다(재발송으로 복구).
 */
@Service
public class RegistrationService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);

    private final UserAccountStore users;
    private final VerificationTokenStore tokens;
    private final IamStore iam;
    private final PasswordHasher hasher;
    private final AccountMailer mailer;
    private final Ids ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    public RegistrationService(
            UserAccountStore users,
            VerificationTokenStore tokens,
            IamStore iam,
            PasswordHasher hasher,
            AccountMailer mailer,
            Ids ids,
            Clock clock,
            TransactionTemplate tx) {
        this.users = users;
        this.tokens = tokens;
        this.iam = iam;
        this.hasher = hasher;
        this.mailer = mailer;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
    }

    public void register(String rawEmail, String password, String rawNickname) {
        EmailAddress email = EmailAddress.parse(rawEmail);
        Nickname nickname = Nickname.parse(rawNickname);
        PasswordPolicy.validate(password);
        String passwordHash = hasher.hash(password);

        Optional<String> token;
        try {
            token = tx.execute(status -> {
                // 닉네임을 먼저 본다. 이메일 중복 여부에 따라 응답이 달라지지 않게 하기 위해서다.
                if (users.existsByNicknameNormalized(nickname.normalized())) {
                    throw nicknameConflict();
                }
                if (users.findByEmailNormalized(email.normalized()).isPresent()) {
                    return Optional.<String>empty();
                }
                UserAccount user = users.insert(
                        ids.next(), email, passwordHash, nickname, AccountStatus.PENDING_VERIFICATION);
                var members = iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow();
                iam.addMember(members.id(), user.id(), clock.instant());
                return Optional.of(issue(user, TokenPurpose.EMAIL_VERIFICATION));
            });
        } catch (DuplicateKeyException e) {
            // 동시 가입 경합. 닉네임이면 충돌로 알리고, 이메일이면 조용히 같은 응답을 준다.
            if (users.existsByNicknameNormalized(nickname.normalized())
                    && users.findByEmailNormalized(email.normalized()).isEmpty()) {
                throw nicknameConflict();
            }
            return;
        }
        if (token != null && token.isPresent()) {
            String value = token.get();
            sendQuietly(() -> mailer.sendEmailVerification(email.value(), value));
        }
    }

    /** 확인 메일 재발송. 계정이 없거나 이미 확인됐어도 호출자에게는 같은 결과다. */
    public void resendVerification(String rawEmail) {
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<String> token = tx.execute(status -> users.findByEmailNormalized(email.normalized())
                .filter(user -> user.status() == AccountStatus.PENDING_VERIFICATION)
                .map(user -> issue(user, TokenPurpose.EMAIL_VERIFICATION)));
        if (token != null && token.isPresent()) {
            String value = token.get();
            sendQuietly(() -> mailer.sendEmailVerification(email.value(), value));
        }
    }

    public void verifyEmail(String token) {
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            var row = tokens.findByHashForUpdate(OneTimeTokens.hash(token))
                    .filter(t -> t.purpose() == TokenPurpose.EMAIL_VERIFICATION)
                    .filter(t -> t.consumedAt() == null && t.expiresAt().isAfter(now))
                    .orElseThrow(RegistrationService::tokenInvalid);
            tokens.markConsumed(row.id(), now);
            UserAccount user = users.findById(row.userId()).orElseThrow(RegistrationService::tokenInvalid);
            if (user.status() == AccountStatus.PENDING_VERIFICATION) {
                users.changeStatus(user.id(), AccountStatus.ACTIVE);
            }
        });
    }

    private String issue(UserAccount user, TokenPurpose purpose) {
        Instant now = clock.instant();
        tokens.consumeAllUnused(user.id(), purpose, now);
        String token = OneTimeTokens.newToken();
        tokens.insert(ids.next(), user.id(), purpose, OneTimeTokens.hash(token), now.plus(purpose.lifetime()), now);
        return token;
    }

    private static void sendQuietly(Runnable send) {
        try {
            send.run();
        } catch (RuntimeException e) {
            // 주소·토큰을 남기지 않는다.
            log.warn("Account mail could not be sent. type={}", e.getClass().getName());
        }
    }

    private static DomainException nicknameConflict() {
        return new DomainException(ErrorCode.NICKNAME_CONFLICT, "이미 사용 중인 닉네임입니다.");
    }

    static DomainException tokenInvalid() {
        return new DomainException(
                ErrorCode.TOKEN_INVALID, "링크가 만료되었거나 이미 사용되었습니다. 새 메일을 요청해 주세요.");
    }
}
