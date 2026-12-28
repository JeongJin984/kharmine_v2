package com.kharmine.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.testsupport.KharmineMySql;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * 런타임 DB 계정 권한: DDL 불가, audit_log는 추가만 (DB 1장, admin ARCH 1장).
 * 별도 스키마와 계정을 만들어 실제 MySQL 권한으로 확인한다.
 */
class RuntimeGrantsIT {

    private static final String SCHEMA = "kharmine_grants_it";
    private static final String RUNTIME_USER = "kh_runtime_it";
    private static final String RUNTIME_PASSWORD = "runtime_it_password";

    @Test
    void runtimeAccountCanOnlyAppendToAuditLogAndCannotChangeSchema() throws Exception {
        // Testcontainers MySQL의 root 비밀번호는 테스트 계정과 같다.
        String rootUrl = KharmineMySql.jdbcUrl();
        try (Connection root = DriverManager.getConnection(rootUrl, "root", KharmineMySql.password());
                Statement statement = root.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SCHEMA);
            statement.execute("CREATE DATABASE " + SCHEMA);
            statement.execute("DROP USER IF EXISTS '" + RUNTIME_USER + "'@'%'");
            statement.execute("CREATE USER '" + RUNTIME_USER + "'@'%' IDENTIFIED BY '" + RUNTIME_PASSWORD + "'");
        }
        String schemaUrl = rootUrl.replace("/kharmine?", "/" + SCHEMA + "?");
        assertThat(schemaUrl).contains(SCHEMA);

        Flyway.configure()
                .dataSource(schemaUrl, "root", KharmineMySql.password())
                .locations("classpath:db/migration")
                .callbacks(new RuntimeGrantsCallback(RUNTIME_USER))
                .load()
                .migrate();

        try (Connection runtime = DriverManager.getConnection(schemaUrl, RUNTIME_USER, RUNTIME_PASSWORD);
                Statement statement = runtime.createStatement()) {
            // 감사 로그: 추가·조회는 되고 수정·삭제는 권한 오류.
            statement.executeUpdate("""
                    INSERT INTO audit_log (id, occurred_at, actor_type, action, target_type, outcome)
                    VALUES (UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), 'SYSTEM', 'TEST', 'TEST', 'SUCCESS')
                    """);
            assertThat(statement.executeQuery("SELECT COUNT(*) FROM audit_log").next()).isTrue();
            assertDenied(() -> statement.executeUpdate("UPDATE audit_log SET reason = 'tampered'"));
            assertDenied(() -> statement.executeUpdate("DELETE FROM audit_log"));
            assertDenied(() -> statement.execute("TRUNCATE TABLE audit_log"));

            // 다른 업무 테이블은 읽고 쓸 수 있다.
            assertThat(statement.executeUpdate("UPDATE app_user SET version = version WHERE 1 = 0")).isZero();
            assertThat(statement.executeUpdate("DELETE FROM verification_token WHERE 1 = 0")).isZero();
            assertThat(statement.executeUpdate("DELETE FROM SPRING_SESSION WHERE 1 = 0")).isZero();
            assertThat(statement.executeQuery("SELECT COUNT(*) FROM BATCH_JOB_INSTANCE").next()).isTrue();

            // 스키마는 바꿀 수 없다.
            assertDenied(() -> statement.execute("CREATE TABLE should_not_exist (id INT)"));
            assertDenied(() -> statement.execute("ALTER TABLE app_user ADD COLUMN x INT"));
            assertDenied(() -> statement.execute("DROP TABLE app_user"));
            // 마이그레이션 이력도 건드릴 수 없다.
            assertDenied(() -> statement.executeUpdate("DELETE FROM flyway_schema_history"));
        }
    }

    @Test
    void callbackDoesNothingWithoutARuntimeAccountAndRejectsUnsafeNames() {
        assertThat(new RuntimeGrantsCallback("").supports(org.flywaydb.core.api.callback.Event.AFTER_MIGRATE, null))
                .isFalse();
        assertThatThrownBy(() -> new RuntimeGrantsCallback("app'@'%' WITH GRANT OPTION --"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private interface SqlAction {
        void run() throws SQLException;
    }

    private static void assertDenied(SqlAction action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(((SQLException) e).getErrorCode())
                        // 1142 table command denied, 1044 database access denied, 1227 privilege required
                        .isIn(1142, 1044, 1227));
    }
}
