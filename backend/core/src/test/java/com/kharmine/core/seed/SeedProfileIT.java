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
                .properties(
                        "APP_ENV=" + appEnv,
                        "DB_URL=" + KharmineMySql.jdbcUrl(),
                        "DB_USERNAME=" + KharmineMySql.username(),
                        "DB_PASSWORD=" + KharmineMySql.password(),
                        // 테스트 DB에는 스키마가 아직 없을 수 있어 여기서만 Flyway를 켠다.
                        "spring.flyway.enabled=true");
    }

    @Test
    void seedProfileRunsSeedersOnceWithoutWeb() {
        try (ConfigurableApplicationContext context = seedApp("local").run()) {
            assertThat(RUNS.get()).isEqualTo(1);
            assertThat(context.getBeansOfType(SeedRunner.class)).hasSize(1);
        }
    }

    @Test
    void demoUsersAreCreatedOnceWithThePasswordFromTheEnvironment() {
        String password = "seed passphrase " + java.util.UUID.randomUUID();
        for (int run = 0; run < 2; run++) {
            try (ConfigurableApplicationContext context =
                    seedApp("local").properties("DEV_SEED_USER_PASSWORD=" + password).run()) {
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
    void withoutASeedPasswordNoDemoUserIsCreatedWithADefault() {
        try (ConfigurableApplicationContext context = seedApp("local").run()) {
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
    void seedProfileRefusesToStartOutsideLocalOrTest() {
        assertThatThrownBy(() -> seedApp("prod").run()).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(RUNS.get()).isZero();
    }
}
