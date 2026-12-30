package com.kharmine.core.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.testsupport.KharmineMySql;
import com.kharmine.core.CoreApplication;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Compose의 seed 작업과 같은 방식: core 앱을 seed 프로필로 띄우면 웹 없이 등록된 데모 데이터만 넣는다. */
class SeedProfileIT {

    private static final AtomicInteger RUNS = new AtomicInteger();

    /**
     * 테스트 DB에 스키마가 아직 없을 수 있어 여기서만 Flyway를 켠다. 공용 설정의 기본값(꺼짐)을 이기도록
     * 명령줄 인수로 준다.
     */
    private static final String MIGRATE_FIRST = "--spring.flyway.enabled=true";

    /**
     * 실행 인수. DB 접속 정보도 인수로 준다. 개발자 셸에 .env가 export돼 있어도(DB_URL 등) 테스트가 그 값을 집어
     * 쓰지 않게 하기 위해서다(환경변수가 기본 속성보다 우선한다).
     */
    private static String[] args(String... extra) {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        values.put("DB_URL", KharmineMySql.jdbcUrl());
        values.put("DB_USERNAME", KharmineMySql.username());
        values.put("DB_PASSWORD", KharmineMySql.password());
        // 셸에 남아 있을 수 있는 값을 비운다. 테스트가 필요한 것만 아래에서 다시 준다.
        values.put("DEV_SEED_USER_PASSWORD", "");
        values.put("BOOTSTRAP_ADMIN_EMAIL", "");
        values.put("BOOTSTRAP_ADMIN_NICKNAME", "");
        values.put("BOOTSTRAP_ADMIN_PASSWORD", "");
        for (String value : extra) {
            int separator = value.indexOf('=');
            values.put(value.substring(0, separator), value.substring(separator + 1));
        }
        java.util.List<String> all = new java.util.ArrayList<>();
        all.add(MIGRATE_FIRST);
        values.forEach((key, value) -> all.add("--" + key + "=" + value));
        return all.toArray(String[]::new);
    }

    @Configuration(proxyBeanMethods = false)
    static class CountingSeederConfiguration {

        @Bean
        DevSeeder countingSeeder() {
            return new DevSeeder() {
                @Override
                public String name() {
                    return "counting";
                }

                @Override
                public void seed() {
                    RUNS.incrementAndGet();
                }
            };
        }
    }

    @BeforeEach
    void reset() {
        RUNS.set(0);
    }

    private static SpringApplicationBuilder seedApp(String appEnv) {
        return new SpringApplicationBuilder(CoreApplication.class, CountingSeederConfiguration.class)
                .profiles(SeedConfiguration.PROFILE)
                .properties("kharmine.test.app-env=" + appEnv);
    }

    @Test
    void seedProfileRunsSeedersOnceWithoutWeb() {
        try (ConfigurableApplicationContext context = seedApp("local").run(args("APP_ENV=local"))) {
            assertThat(RUNS.get()).isEqualTo(1);
            assertThat(context.getBeansOfType(SeedRunner.class)).hasSize(1);
        }
    }

    @Test
    void demoUsersAreCreatedOnceWithThePasswordFromTheEnvironment() {
        String password = "seed passphrase " + java.util.UUID.randomUUID();
        for (int run = 0; run < 2; run++) {
            try (ConfigurableApplicationContext context =
                    seedApp("local").run(args("APP_ENV=local", "DEV_SEED_USER_PASSWORD=" + password))) {
                var jdbc = context.getBean(org.springframework.jdbc.core.simple.JdbcClient.class);
                assertThat(jdbc.sql("""
                                        SELECT COUNT(*) FROM app_user
                                        WHERE email_normalized IN ('demo-a@example.com', 'demo-b@example.com')
                                          AND account_status = 'ACTIVE'
                                        """)
                                .query(Integer.class)
                                .single())
                        .isEqualTo(2);
                // 회원 그룹에만 들어간다(운영 권한 없음).
                assertThat(jdbc.sql("""
                                        SELECT COUNT(*) FROM user_group_member m
                                        JOIN app_user u ON u.id = m.user_id
                                        JOIN user_group g ON g.id = m.group_id
                                        WHERE u.email_normalized = 'demo-a@example.com' AND g.code <> 'GROUP_MEMBERS'
                                        """)
                                .query(Integer.class)
                                .single())
                        .isZero();
            }
        }
    }

    @Test
    void demoUsersStartEmpty() {
        try (ConfigurableApplicationContext context =
                seedApp("local").run(args("APP_ENV=local", "DEV_SEED_USER_PASSWORD=seed passphrase "
                        + java.util.UUID.randomUUID()))) {
            var jdbc = context.getBean(org.springframework.jdbc.core.simple.JdbcClient.class);
            // 계좌·포트폴리오·글을 미리 만들지 않는다(jay 2026-12-28).
            for (String owned : java.util.List.of(
                    "asset_account WHERE owner_user_id", "portfolio WHERE owner_user_id",
                    "community_post WHERE author_user_id")) {
                assertThat(jdbc.sql("SELECT COUNT(*) FROM " + owned
                                + " IN (SELECT id FROM app_user WHERE email_normalized LIKE 'demo-_@example.com')")
                        .query(Integer.class).single()).isZero();
            }
        }
    }

    @Test
    void withoutASeedPasswordNoDemoUserIsCreatedWithADefault() {
        try (ConfigurableApplicationContext context = seedApp("local").run(args("APP_ENV=local"))) {
            var hasher = context.getBean(com.kharmine.common.application.identity.PasswordHasher.class);
            var jdbc = context.getBean(org.springframework.jdbc.core.simple.JdbcClient.class);
            // 앞선 테스트가 만들었을 수 있다. 있더라도 흔한 기본 비밀번호로는 열리지 않는다.
            for (String hash : jdbc.sql("SELECT password_hash FROM app_user WHERE email_normalized LIKE 'demo-%'")
                    .query(String.class)
                    .list()) {
                for (String guess : java.util.List.of("admin", "password", "demo", "kharmine", "changeme1234")) {
                    assertThat(hasher.matches(guess, hash)).isFalse();
                }
            }
        }
    }

    @Test
    void localAdminFromEnvironmentIsCreatedOnceAndKeepsItsPassword() {
        String email = "seed-admin-" + java.util.UUID.randomUUID() + "@example.com";
        String nickname = "s" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String first = "first admin passphrase 1";
        for (String password : java.util.List.of(first, "changed in env later 2")) {
            try (ConfigurableApplicationContext context = seedApp("local").run(args("APP_ENV=local", "BOOTSTRAP_ADMIN_EMAIL=" + email, "BOOTSTRAP_ADMIN_NICKNAME=" + nickname, "BOOTSTRAP_ADMIN_PASSWORD=" + password))) {
                var jdbc = context.getBean(org.springframework.jdbc.core.simple.JdbcClient.class);
                var hasher = context.getBean(com.kharmine.common.application.identity.PasswordHasher.class);
                // 만드는 것은 운영자 계정이다. 서비스 회원 계정은 생기지 않는다(ADR 0039).
                assertThat(jdbc.sql("""
                                        SELECT GROUP_CONCAT(g.code ORDER BY g.code) FROM operator_account o
                                        JOIN operator_group_member m ON m.operator_id = o.id
                                        JOIN user_group g ON g.id = m.group_id
                                        WHERE o.email_normalized = ? AND o.account_status = 'ACTIVE'
                                        """)
                                .param(email)
                                .query(String.class)
                                .single())
                        .isEqualTo("GROUP_OPERATORS");
                assertThat(jdbc.sql("SELECT COUNT(*) FROM app_user WHERE email_normalized = ?")
                                .param(email)
                                .query(Integer.class)
                                .single())
                        .isZero();
                // 이미 있는 계정의 비밀번호는 .env 값을 바꿔도 덮어쓰지 않는다.
                String hash = jdbc.sql("SELECT password_hash FROM operator_account WHERE email_normalized = ?")
                        .param(email)
                        .query(String.class)
                        .single();
                assertThat(hasher.matches(first, hash)).isTrue();
            }
        }
    }

    @Test
    void partlySetAdminValuesFailInsteadOfBeingSkipped() {
        assertThatThrownBy(() -> seedApp("local").run(args("APP_ENV=local", "BOOTSTRAP_ADMIN_EMAIL=only-email@example.com")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BOOTSTRAP_ADMIN_PASSWORD");
    }

    @Test
    void adminWithATooShortPasswordIsRejected() {
        assertThatThrownBy(() -> seedApp("local").run(args("APP_ENV=local", "BOOTSTRAP_ADMIN_EMAIL=short-" + java.util.UUID.randomUUID() + "@example.com", "BOOTSTRAP_ADMIN_NICKNAME=shortpw" + java.util.UUID.randomUUID().toString().substring(0, 6), "BOOTSTRAP_ADMIN_PASSWORD=admin")))
                .isInstanceOf(com.kharmine.common.domain.error.DomainException.class);
    }

    @Test
    void seedProfileRefusesToStartOutsideLocalOrTest() {
        assertThatThrownBy(() -> seedApp("prod").run(args("APP_ENV=prod"))).isInstanceOf(IllegalStateException.class);
        assertThat(RUNS.get()).isZero();
    }
}
