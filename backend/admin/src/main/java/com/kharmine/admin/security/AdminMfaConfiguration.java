package com.kharmine.admin.security;

import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.identity.AdminMfaService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.identity.MfaStore;
import com.kharmine.common.application.operator.OperatorSessionStore;
import com.kharmine.common.integrations.crypto.AesGcmMfaSecretCipher;
import com.kharmine.common.integrations.secret.SecretReference;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 2단계 인증 설정 (ADR 0018). 운영은 필수({@code ProductionReadinessGuard}), 로컬은 {@code ADMIN_MFA_REQUIRED}로 고른다.
 * 켜져 있는데 암호화 키가 없으면 앱이 뜨지 않는다.
 */
@Configuration(proxyBeanMethods = false)
public class AdminMfaConfiguration {

    @Bean
    AdminMfaPolicy adminMfaPolicy(@Value("${kharmine.admin.mfa.required}") boolean required) {
        return new AdminMfaPolicy(required);
    }

    @Bean
    @ConditionalOnBooleanProperty("kharmine.admin.mfa.required")
    AdminMfaService adminMfaService(
            @Value("${kharmine.admin.mfa.key-ref}") String keyRef,
            MfaStore store, OperatorSessionStore sessions, LoginRateLimiter limiter, AuditLog audit, TransactionTemplate tx,
            Clock clock) {
        return new AdminMfaService(
                store, new AesGcmMfaSecretCipher(SecretReference.resolve("ADMIN_MFA_KEY_REF", keyRef)), sessions,
                limiter, audit, tx, clock);
    }
}
