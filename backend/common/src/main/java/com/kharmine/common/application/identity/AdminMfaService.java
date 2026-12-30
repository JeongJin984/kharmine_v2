package com.kharmine.common.application.identity;

import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.operator.OperatorSessionStore;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.Base32;
import com.kharmine.common.domain.identity.Totp;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 운영자 2단계 인증 (admin SPEC A1, ADR 0018): 인증 앱의 6자리 코드와 일회용 복구 코드 10개.
 * admin 앱만 쓰므로 admin 설정에서 만든다. 비밀·코드는 로그와 감사 로그에 남기지 않는다.
 */
public class AdminMfaService {

    public static final int RECOVERY_CODES = 10;
    private static final int RECOVERY_CODE_BYTES = 10;
    private static final Logger log = LoggerFactory.getLogger(AdminMfaService.class);

    private final MfaStore store;
    private final MfaSecretCipher cipher;
    private final OperatorSessionStore sessions;
    private final LoginRateLimiter limiter;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public AdminMfaService(
            MfaStore store, MfaSecretCipher cipher, OperatorSessionStore sessions, LoginRateLimiter limiter, AuditLog audit,
            TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.sessions = sessions;
        this.limiter = limiter;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    public boolean isEnrolled(UUID userId) {
        return store.isEnrolled(userId);
    }

    public int unusedRecoveryCodes(UUID userId) {
        return store.unusedRecoveryCodes(userId);
    }

    /** 등록 화면에 쓸 새 비밀. 확인될 때까지 세션에 두므로 암호화해서 돌려준다. */
    public byte[] newPendingSecret(UUID userId) {
        byte[] secret = new byte[Totp.SECRET_BYTES];
        random.nextBytes(secret);
        return cipher.encrypt(userId, secret);
    }

    /** 인증 앱에 입력할 값(Base32). 세션의 값을 풀 수 없으면 비어 있다. */
    public Optional<String> manualKey(UUID userId, byte[] pendingSecret) {
        return cipher.decrypt(userId, pendingSecret).map(Base32::encode);
    }

    /**
     * 코드로 확인한 뒤 등록한다. {@code replace}면 기존 등록과 복구 코드를 한 번에 바꾼다.
     * 이 세션을 뺀 다른 세션은 끊는다.
     *
     * @return 복구 코드. 다시 볼 수 없다.
     */
    public List<String> enroll(
            UUID userId, byte[] pendingSecret, String rawCode, boolean replace, String currentSessionId,
            String requestId) {
        requireNotLimited(userId);
        OptionalLong step = cipher.decrypt(userId, pendingSecret)
                .map(secret -> Totp.matchingStep(secret, normalize(rawCode), clock.instant()))
                .orElse(OptionalLong.empty());
        if (step.isEmpty()) {
            throw invalidCode(userId);
        }
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODES; i++) {
            byte[] bytes = new byte[RECOVERY_CODE_BYTES];
            random.nextBytes(bytes);
            codes.add(Base32.encode(bytes));
        }
        tx.executeWithoutResult(status -> {
            if (replace) {
                store.delete(userId);
            }
            if (!store.insert(userId, pendingSecret, step.getAsLong(),
                    codes.stream().map(OneTimeTokens::hash).toList(), clock.instant())) {
                throw new DomainException(ErrorCode.FORBIDDEN, "이미 2단계 인증이 등록되어 있습니다.");
            }
            sessions.terminateAllOfOperator(userId, currentSessionId);
            audit.operatorSuccess(userId, "MFA_ENROLL", "OPERATOR", userId.toString(), "본인 등록", requestId, null,
                    Map.of("replaced", replace));
        });
        return codes.stream().map(code -> code.replaceAll("(.{4})(?=.)", "$1-")).toList();
    }

    /**
     * 6자리 코드 또는 복구 코드를 확인한다. 둘 다 한 번만 쓸 수 있다.
     *
     * @return 복구 코드를 썼으면 남은 개수
     */
    public OptionalInt verify(UUID userId, String rawCode, String requestId) {
        requireNotLimited(userId);
        String code = normalize(rawCode);
        if (code.matches("[0-9]{6}")) {
            Optional<byte[]> secret = store.findSecret(userId).flatMap(sealed -> {
                Optional<byte[]> opened = cipher.decrypt(userId, sealed);
                if (opened.isEmpty()) {
                    log.error("Stored MFA secret could not be decrypted. Was ADMIN_MFA_KEY changed?");
                }
                return opened;
            });
            OptionalLong step = secret.map(value -> Totp.matchingStep(value, code, clock.instant()))
                    .orElse(OptionalLong.empty());
            if (step.isEmpty() || !store.consumeStep(userId, step.getAsLong())) {
                throw invalidCode(userId);
            }
            return OptionalInt.empty();
        }
        Integer left = tx.execute(status -> {
            if (!store.consumeRecoveryCode(userId, OneTimeTokens.hash(code), clock.instant())) {
                return null;
            }
            int remaining = store.unusedRecoveryCodes(userId);
            audit.operatorSuccess(userId, "MFA_RECOVERY_CODE_USED", "OPERATOR", userId.toString(), "복구 코드로 로그인", requestId,
                    null, Map.of("remaining", remaining));
            return remaining;
        });
        if (left == null) {
            throw invalidCode(userId);
        }
        return OptionalInt.of(left);
    }

    private static String normalize(String code) {
        return code == null ? "" : code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    private void requireNotLimited(UUID userId) {
        OptionalLong retryAfter = limiter.retryAfterSeconds(key(userId));
        if (retryAfter.isPresent()) {
            throw new DomainException(ErrorCode.RATE_LIMITED, "시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.",
                    Map.of("retryAfterSeconds", Long.toString(retryAfter.getAsLong())));
        }
    }

    private DomainException invalidCode(UUID userId) {
        limiter.recordFailure(key(userId));
        Telemetry.authenticationFailed();
        return new DomainException(ErrorCode.INVALID_CREDENTIALS, "코드가 올바르지 않거나 이미 사용했습니다.");
    }

    private static String key(UUID userId) {
        return "mfa:" + userId;
    }
}
