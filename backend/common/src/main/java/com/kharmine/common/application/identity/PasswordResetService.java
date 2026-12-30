package com.kharmine.common.application.identity;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.PasswordPolicy;
import com.kharmine.common.domain.identity.TokenPurpose;
import com.kharmine.common.domain.identity.UserAccount;
import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 일회용 링크로 비밀번호를 정한다 (AUTH-02·04, ADR 0036). 새 계정의 첫 비밀번호와 잊어버린 비밀번호가 같은 경로다.
 * 링크는 운영자가 어드민에서 내고 직접 전달한다. 메일은 보내지 않는다.
 * 성공하면 그 사용자의 세션과 AI 연결 키를 모두 끊는다.
 */
@Service
public class PasswordResetService {

    private final UserAccountStore users;
    private final VerificationTokenStore tokens;
    private final SessionStore sessions;
    private final AiAccessKeyService.Store aiKeys;
    private final PasswordHasher hasher;
    private final Clock clock;
    private final TransactionTemplate tx;

    public PasswordResetService(
            UserAccountStore users,
            VerificationTokenStore tokens,
            SessionStore sessions,
            AiAccessKeyService.Store aiKeys,
            PasswordHasher hasher,
            Clock clock,
            TransactionTemplate tx) {
        this.users = users;
        this.tokens = tokens;
        this.sessions = sessions;
        this.aiKeys = aiKeys;
        this.hasher = hasher;
        this.clock = clock;
        this.tx = tx;
    }

    public void reset(String token, String newPassword) {
        PasswordPolicy.validate(newPassword);
        String newHash = hasher.hash(newPassword);
        tx.executeWithoutResult(status -> {
            Instant now = clock.instant();
            var row = tokens.findByHashForUpdate(OneTimeTokens.hash(token))
                    .filter(t -> t.purpose() == TokenPurpose.PASSWORD_RESET)
                    .filter(t -> t.consumedAt() == null && t.expiresAt().isAfter(now))
                    .orElseThrow(PasswordResetService::tokenInvalid);
            UserAccount user = users.findById(row.userId())
                    .filter(account -> account.status() == AccountStatus.ACTIVE
                            || account.status() == AccountStatus.PENDING_VERIFICATION)
                    .orElseThrow(PasswordResetService::tokenInvalid);
            tokens.markConsumed(row.id(), now);
            tokens.consumeAllUnused(user.id(), TokenPurpose.PASSWORD_RESET, now);
            users.changePasswordHash(user.id(), newHash);
            if (user.status() == AccountStatus.PENDING_VERIFICATION) {
                // 첫 비밀번호를 정하면 계정이 활성화된다.
                users.changeStatus(user.id(), AccountStatus.ACTIVE);
            }
            sessions.terminateAllOfUser(user.id(), null);
            // 계정을 빼앗겼다 되찾는 경로이므로 그 사이 만들어졌을 수 있는 키도 없앤다.
            aiKeys.deleteAllOfUser(user.id());
        });
    }

    private static DomainException tokenInvalid() {
        return new DomainException(
                ErrorCode.TOKEN_INVALID, "링크가 만료되었거나 이미 사용되었습니다. 관리자에게 새 링크를 요청해 주세요.");
    }
}
