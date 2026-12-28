package com.kharmine.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.testsupport.KharmineMySql;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** Compose의 migrate 작업과 같은 방식: core 앱을 migrate 프로필로 띄우면 웹 없이 Flyway만 적용한다 (ARCH 3장). */
class MigrateProfileIT {

    @Test
    void migrateProfileStartsWithoutWebAndAppliesMigrations() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(CoreApplication.class)
                .profiles(CoreApplication.MIGRATE_PROFILE)
                // 인수로 준다. 셸에 .env가 export돼 있어도 그 값을 집어 쓰지 않게 한다.
                .run(
                        "--DB_URL=" + KharmineMySql.jdbcUrl(),
                        "--DB_USERNAME=" + KharmineMySql.username(),
                        "--DB_PASSWORD=" + KharmineMySql.password(),
                        "--DB_MIGRATION_USERNAME=" + KharmineMySql.username(),
                        "--DB_MIGRATION_PASSWORD=" + KharmineMySql.password(),
                        "--APP_ENV=test",
                        "--DB_RUNTIME_USERNAME=")) {
            Integer applied = context.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1", Integer.class);
            assertThat(applied).isGreaterThanOrEqualTo(4);
            assertThat(context.getBeansOfType(org.springframework.boot.web.server.WebServer.class)).isEmpty();
            assertThat(SpringApplication.exit(context)).isZero();
        }
    }
}
