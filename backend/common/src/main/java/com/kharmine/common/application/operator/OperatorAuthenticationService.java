package com.kharmine.common.application.operator;

import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.identity.PasswordHasher;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.OperatorAccount;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영자 이메일·비밀번호 확인 (admin WEB 2.1, ADR 0039). 운영자 계정 표만 본다. 회원 계정으로는 로그인할 수 없다.
 * 실패 문구는 계정 존재 여부와 무관하게 같고, 계정 해시·IP별로 실패 횟수를 제한한다(회원 로그인과 셈을 따로 한다).
 */
@Service
public class OperatorAuthenticationService {

    private final OperatorAccountStore operators;
    private final PasswordHasher hasher;
    private final LoginRateLimiter limiter;
    private final Clock clock;
    private final TransactionTemplate tx;
    /** 없는 계정일 때도 같은 시간이 걸리도록 비교에 쓰는 해시. */
    private final String decoyHash;

    public OperatorAuthenticationService(
            OperatorAccountStore operators, PasswordHasher hasher, LoginRateLimiter limiter, Clock clock,
            TransactionTemplate tx) {
        this.operators = operators;
        this.hasher = hasher;
        this.limiter = limiter;
        this.clock = clock;
        this.tx = tx;
        this.decoyHash = hasher.hash(UUID.randomUUID().toString());
    }

    /** 비밀번호 계산은 오래 걸리므로 트랜잭션(DB 연결) 밖에서 한다. */
    public OperatorAccount login(String rawEmail, String password, String clientIp) {
        String emailNormalized;
        try {
            emailNormalized = EmailAddress.parse(rawEmail).normalized();
        } catch (DomainException e) {
            // 형식이 틀린 이메일도 같은 실패로 취급한다.
            emailNormalized = rawEmail == null ? "" : rawEmail.strip();
        }
        String accountKey = "operator:" + OneTimeTokens.sha256Hex(emailNormalized);
        String ipKey = "operator-ip:" + (clientIp == null ? "unknown" : clientIp);
        requireNotLimited(accountKey);
        requireNotLimited(ipKey);

        Optional<OperatorAccount> found = operators.findByEmailNormalized(emailNormalized);
        String hash = found.map(OperatorAccount::passwordHash).orElse(null);
        boolean matches = hasher.matches(password == null ? "" : password, hash == null ? decoyHash : hash);
        if (found.isEmpty() || hash == null || !matches) {
            limiter.recordFailure(accountKey);
            limiter.recordFailure(ipKey);
            throw invalidCredentials();
        }
        OperatorAccount operator = found.get();
        // 비밀번호가 맞은 뒤에만 상태를 알려 준다.
        switch (operator.status()) {
            case ACTIVE -> {
            }
            case SUSPENDED -> throw new DomainException(ErrorCode.ACCOUNT_SUSPENDED, "이용이 정지된 계정입니다.");
            default -> throw invalidCredentials();
        }
        tx.executeWithoutResult(status -> operators.recordLogin(operator.id(), clock.instant()));
        return operator;
    }

    /** 이미 로그인한 운영자의 비밀번호 재확인(재인증). 트랜잭션 안에서 부르지 않는다. */
    public void verifyPassword(UUID operatorId, String password) {
        String accountKey = "operator-reauth:" + operatorId;
        requireNotLimited(accountKey);
        OperatorAccount operator = operators.findById(operatorId)
                .filter(account -> account.status() == AccountStatus.ACTIVE)
                .orElseThrow(OperatorAuthenticationService::invalidCredentials);
        if (operator.passwordHash() == null
                || !hasher.matches(password == null ? "" : password, operator.passwordHash())) {
            limiter.recordFailure(accountKey);
            throw invalidCredentials();
        }
    }

    private void requireNotLimited(String key) {
        OptionalLong retryAfter = limiter.retryAfterSeconds(key);
        if (retryAfter.isPresent()) {
            throw new DomainException(
                    ErrorCode.RATE_LIMITED,
                    "시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.",
                    Map.of("retryAfterSeconds", Long.toString(retryAfter.getAsLong())));
        }
    }

    private static DomainException invalidCredentials() {
        Telemetry.authenticationFailed();
        return new DomainException(ErrorCode.INVALID_CREDENTIALS, "이메일 또는 비밀번호가 올바르지 않습니다.");
    }
}
