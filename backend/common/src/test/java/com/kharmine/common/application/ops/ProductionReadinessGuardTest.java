package com.kharmine.common.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

/** AT-57 운영에서 MOCK 시세·기본 비밀·MFA 꺼짐 차단. */
class ProductionReadinessGuardTest {

    private static final String SECRET = "k3Zp-9vQx7-Lm2wT8r";

    /** 모두 갖춘 운영 설정. */
    private static MockEnvironment production() {
        return new MockEnvironment()
                .withProperty("APP_ENV", "prod")
                .withProperty("MARKET_DATA_PROVIDER", "LS_SEC")
                .withProperty("ADMIN_MFA_REQUIRED", "true")
                .withProperty("spring.datasource.username", "app")
                .withProperty("spring.datasource.password", SECRET)
                .withProperty("server.servlet.session.cookie.secure", "true")
                .withProperty("APP_PUBLIC_ORIGIN", "https://kharmine.example")
                .withProperty("PRODUCTION_READINESS_APPROVED", "true");
    }

    @Test
    @DisplayName("AT-57 설정이 모두 맞으면 통과하고, 관리자 MFA 설정이 없으면 운영으로 뜨지 않는다")
    void at57_blocksWhileAdminMfaIsNotRequired() {
        assertThat(ProductionReadinessGuard.problems(production())).isEmpty();
        for (String off : new String[] {"false", "", "yes"}) {
            assertThat(ProductionReadinessGuard.problems(production().withProperty("ADMIN_MFA_REQUIRED", off)))
                    .containsExactly("ADMIN_MFA_NOT_REQUIRED");
        }
    }

    @ParameterizedTest(name = "AT-57 {0}={1} → {2}")
    @CsvSource({
        "MARKET_DATA_PROVIDER, MOCK, MOCK_MARKET_DATA",
        "MARKET_DATA_MODE, MOCK, MOCK_MARKET_DATA",
        "spring.datasource.password, kharmine, DEFAULT_OR_WEAK_DB_PASSWORD",
        "spring.datasource.password, __GENERATE__, DEFAULT_OR_WEAK_DB_PASSWORD",
        "spring.datasource.password, '', DEFAULT_OR_WEAK_DB_PASSWORD",
        "DEV_SEED_USER_PASSWORD, something, DEVELOPMENT_ACCOUNT_CONFIGURED",
        "BOOTSTRAP_ADMIN_PASSWORD, something, DEVELOPMENT_ACCOUNT_CONFIGURED",
        "MARKET_DATA_APP_KEY, raw-key, PLAINTEXT_KEY_CONFIGURED",
        "MARKET_DATA_APP_SECRET, raw-secret, PLAINTEXT_KEY_CONFIGURED",
        "ADMIN_MFA_SECRET_KEY, raw-key, PLAINTEXT_KEY_CONFIGURED",
        "AWS_SECRET_ACCESS_KEY, static-key, PLAINTEXT_KEY_CONFIGURED",
        "REPORT_STORAGE_ENDPOINT, http://objectstore:8333, LOCAL_REPORT_STORAGE_ENDPOINT",
        "server.servlet.session.cookie.secure, false, INSECURE_SESSION_COOKIE",
        "APP_PUBLIC_ORIGIN, http://kharmine.example, PUBLIC_ORIGIN_NOT_HTTPS",
        "PRODUCTION_READINESS_APPROVED, false, RELEASE_GATES_NOT_APPROVED",
    })
    void at57_blocksUnsafeProductionSettings(String name, String value, String problem) {
        assertThat(ProductionReadinessGuard.problems(production().withProperty(name, value))).contains(problem);
    }

    @Test
    void aMissingProviderSettingCountsAsMock() {
        MockEnvironment env = new MockEnvironment().withProperty("APP_ENV", "prod");
        assertThat(ProductionReadinessGuard.problems(env))
                .contains("MOCK_MARKET_DATA", "DEFAULT_OR_WEAK_DB_PASSWORD", "RELEASE_GATES_NOT_APPROVED");
    }

    @Test
    @DisplayName("GATE-02·05 승인 전 실제 시세는 localhost에서만 뜬다")
    void liveDataStaysOnThisMachineOutsideProduction() {
        MockEnvironment live = new MockEnvironment()
                .withProperty("APP_ENV", "local")
                .withProperty("MARKET_DATA_PROVIDER", "LS_SEC")
                .withProperty("APP_PUBLIC_ORIGIN", "http://localhost:8088");
        assertThat(ProductionReadinessGuard.problems(live)).isEmpty();
        for (String origin : new String[] {"https://kharmine.example", "http://localhost.evil.example", "http://192.168.0.5"}) {
            assertThat(ProductionReadinessGuard.problems(live.withProperty("APP_PUBLIC_ORIGIN", origin)))
                    .containsExactly("LIVE_MARKET_DATA_NOT_APPROVED_FOR_PUBLIC_ORIGIN");
        }
    }

    @Test
    @DisplayName("AT-122 스테이징(APP_ENV=stage)은 공개 주소·http·실제 시세로 뜨고, 개발 환경은 공개 주소에서 실제 시세를 못 쓴다")
    void stagingRunsOnAPublicOriginWithLiveDataOverHttp() {
        MockEnvironment staging = new MockEnvironment()
                .withProperty("APP_ENV", "stage")
                .withProperty("MARKET_DATA_PROVIDER", "LS_SEC")
                .withProperty("APP_PUBLIC_ORIGIN", "http://staging.example")
                .withProperty("server.servlet.session.cookie.secure", "false")
                .withProperty("ADMIN_MFA_REQUIRED", "false")
                .withProperty("spring.datasource.username", "kharmine_app")
                .withProperty("spring.datasource.password", "a-long-random-staging-password");
        assertThat(ProductionReadinessGuard.problems(staging)).isEmpty();
        // 모의 시세로도 뜬다. 출시 게이트 승인은 요구하지 않는다.
        assertThat(ProductionReadinessGuard.problems(staging.withProperty("MARKET_DATA_PROVIDER", "MOCK"))).isEmpty();

        // 같은 설정이라도 개발 환경(local)이면 공개 주소에서 실제 시세가 막힌다.
        MockEnvironment local = new MockEnvironment()
                .withProperty("APP_ENV", "local")
                .withProperty("MARKET_DATA_PROVIDER", "LS_SEC")
                .withProperty("APP_PUBLIC_ORIGIN", "http://staging.example");
        assertThat(ProductionReadinessGuard.problems(local))
                .containsExactly("LIVE_MARKET_DATA_NOT_APPROVED_FOR_PUBLIC_ORIGIN");
    }

    @ParameterizedTest(name = "AT-122 스테이징 {0}={1} → {2}")
    @CsvSource({
        "ACCOUNT_IMPORT_ENABLED, true, ACCOUNT_IMPORT_NOT_APPROVED",
        "spring.datasource.password, kharmine, DEFAULT_OR_WEAK_DB_PASSWORD",
        "DEV_SEED_USER_PASSWORD, something, DEVELOPMENT_ACCOUNT_CONFIGURED",
        "BOOTSTRAP_ADMIN_PASSWORD, something, DEVELOPMENT_ACCOUNT_CONFIGURED",
        "LS_SEC_APP_KEY, raw-key, PLAINTEXT_KEY_CONFIGURED",
        "ADMIN_MFA_SECRET_KEY, raw-key, PLAINTEXT_KEY_CONFIGURED",
        "AWS_SECRET_ACCESS_KEY, static-key, PLAINTEXT_KEY_CONFIGURED",
        "REPORT_STORAGE_ENDPOINT, http://objectstore:8333, LOCAL_REPORT_STORAGE_ENDPOINT",
    })
    void stagingHandlesSecretsLikeProduction(String name, String value, String problem) {
        MockEnvironment staging = new MockEnvironment()
                .withProperty("APP_ENV", "stage")
                .withProperty("APP_PUBLIC_ORIGIN", "http://staging.example")
                .withProperty("spring.datasource.username", "kharmine_app")
                .withProperty("spring.datasource.password", "a-long-random-staging-password");
        assertThat(ProductionReadinessGuard.problems(staging.withProperty(name, value))).containsExactly(problem);
    }

    @Test
    @DisplayName("AT-84 계좌 불러오기는 운영과 공개 주소에서 켤 수 없다")
    void accountImportStaysOnThisMachine() {
        assertThat(ProductionReadinessGuard.problems(production().withProperty("ACCOUNT_IMPORT_ENABLED", "true")))
                .contains("ACCOUNT_IMPORT_NOT_APPROVED");
        MockEnvironment local = new MockEnvironment()
                .withProperty("APP_ENV", "local")
                .withProperty("ACCOUNT_IMPORT_ENABLED", "true")
                .withProperty("APP_PUBLIC_ORIGIN", "http://localhost:8088");
        assertThat(ProductionReadinessGuard.problems(local)).isEmpty();
        assertThat(ProductionReadinessGuard.problems(local.withProperty("APP_PUBLIC_ORIGIN", "https://kharmine.example")))
                .containsExactly("ACCOUNT_IMPORT_NOT_APPROVED");
    }

    @Test
    void unknownOrMissingEnvironmentIsRefusedAndLocalIsAllowed() {
        assertThat(ProductionReadinessGuard.problems(new MockEnvironment())).containsExactly("APP_ENV_INVALID");
        assertThat(ProductionReadinessGuard.problems(new MockEnvironment().withProperty("APP_ENV", "production")))
                .containsExactly("APP_ENV_INVALID");
        assertThat(ProductionReadinessGuard.problems(new MockEnvironment().withProperty("APP_ENV", "local"))).isEmpty();
    }

    @Test
    @DisplayName("AT-57 컨텍스트 시작이 실제로 실패하고, 메시지에 설정값이 없다")
    void at57_contextStartupFailsWithoutLeakingValues() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(production().withProperty("MARKET_DATA_APP_SECRET", "raw-secret-value"));
            context.register(ProductionReadinessGuard.class);
            assertThatThrownBy(context::refresh)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("PLAINTEXT_KEY_CONFIGURED")
                    .hasMessageNotContaining("raw-secret-value")
                    .hasMessageNotContaining(SECRET);
        }
    }
}
