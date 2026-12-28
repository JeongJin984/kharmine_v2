package com.kharmine.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.testsupport.KharmineMySql;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;

/** 빈 DB에서 전체 마이그레이션이 적용되는지 (M0 완료 기준, TEST 6장 마이그레이션 테스트). */
class EmptyDatabaseMigrationIT {

    @Test
    void migratesEmptyDatabaseAndIsIdempotent() throws Exception {
        Flyway flyway = Flyway.configure()
                .dataSource(KharmineMySql.jdbcUrl(), KharmineMySql.username(), KharmineMySql.password())
                .locations("classpath:db/migration")
                .load();

        MigrateResult first = flyway.migrate();
        MigrateResult second = flyway.migrate();

        assertThat(first.success).isTrue();
        assertThat(second.migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();

        Set<String> tables = new HashSet<>();
        try (Connection connection = DriverManager.getConnection(
                        KharmineMySql.jdbcUrl(), KharmineMySql.username(), KharmineMySql.password());
                Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            assertThat(tables).contains(
                    "SPRING_SESSION",
                    "SPRING_SESSION_ATTRIBUTES",
                    "BATCH_JOB_INSTANCE",
                    "BATCH_JOB_EXECUTION",
                    "BATCH_JOB_EXECUTION_PARAMS",
                    "BATCH_STEP_EXECUTION",
                    "BATCH_JOB_EXECUTION_CONTEXT",
                    "BATCH_STEP_EXECUTION_CONTEXT",
                    "BATCH_JOB_INSTANCE_SEQ",
                    "BATCH_JOB_EXECUTION_SEQ",
                    "BATCH_STEP_EXECUTION_SEQ");

            // 세션 시간대가 UTC인지 (ARCH 4장).
            try (ResultSet rs = statement.executeQuery("SELECT @@session.time_zone")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isIn("+00:00", "UTC");
            }
        }
    }
}
