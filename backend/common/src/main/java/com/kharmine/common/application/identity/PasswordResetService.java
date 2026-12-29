package com.kharmine.common.application.identity;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.PasswordPolicy;
import com.kharmine.common.domain.identity.TokenPurpose;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 비밀번호 재설정 (AUTH-04). 요청 응답은 항상 같고, 성공하면 그 사용자의 세션과 AI 연결 키를 모두 끊는다. */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private final UserAccountStore users;
    private final VerificationTokenStore tokens;
    private final SessionStore sessions;
    private final AiAccessKeyService.Store aiKeys;
    private final PasswordHasher hasher;
    private final AccountMailer mailer;
    private final Ids ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    public PasswordResetService(
            UserAccountStore users,
            VerificationTokenStore tokens,
            SessionStore sessions,
            AiAccessKeyService.Store aiKeys,
            PasswordHasher hasher,
            AccountMailer mailer,
            Ids ids,
            Clock clock,
            TransactionTemplate tx) {
        this.users = users;
        this.tokens = tokens;
        this.sessions = sessions;
        this.aiKeys = aiKeys;
        this.hasher = hasher;
        this.mailer = mailer;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
    }

    public void request(String rawEmail) {
        EmailAddress email = EmailAddress.parse(rawEmail);
        Optional<String> token = tx.execute(status -> users.findByEmailNormalized(email.normalized())
                .filter(user -> user.status() == AccountStatus.ACTIVE)
                .map(user -> {
                    Instant now = clock.instant();
                    tokens.consumeAllUnused(user.id(), TokenPurpose.PASSWORD_RESET, now);
                    String value = OneTimeTokens.newToken();
                    tokens.insert(ids.next(), user.id(), TokenPurpose.PASSWORD_RESET, OneTimeTokens.hash(value),
                            now.plus(TokenPurpose.PASSWORD_RESET.lifetime()), now);
                    return value;
                }));
        if (token != null && token.isPresent()) {
            try {
                mailer.sendPasswordReset(email.value(), token.get());
            } catch (RuntimeException e) {
                // 주소·토큰을 남기지 않는다.
                log.warn("Account mail could not be sent. type={}", e.getClass().getName());
            }
        }
    }

    public void reset(String token, String newPassword) {
        PasswordPolicy.validate(newPassword);
        String newHash = hasher.hash(newPassword);
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            var row = tokens.findByHashForUpdate(OneTimeTokens.hash(token))
                    .filter(t -> t.purpose() == TokenPurpose.PASSWORD_RESET)
                    .filter(t -> t.consumedAt() == null && t.expiresAt().isAfter(now))
                    .orElseThrow(RegistrationService::tokenInvalid);
            UserAccount user = users.findById(row.userId())
                    .filter(account -> account.status() == AccountStatus.ACTIVE)
                    .orElseThrow(RegistrationService::tokenInvalid);
            tokens.markConsumed(row.id(), now);
            tokens.consumeAllUnused(user.id(), TokenPurpose.PASSWORD_RESET, now);
            users.changePasswordHash(user.id(), newHash);
            sessions.terminateAllOfUser(user.id(), null);
            // 계정을 빼앗겼다 되찾는 경로이므로 그 사이 만들어졌을 수 있는 키도 없앤다.
            aiKeys.deleteAllOfUser(user.id());
        });
    }
}
