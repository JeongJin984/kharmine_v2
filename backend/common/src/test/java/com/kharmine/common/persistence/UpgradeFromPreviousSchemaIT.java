package com.kharmine.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.testsupport.KharmineMySql;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 직전 스키마 버전(M0, V0004)에서 최신으로 올리는 마이그레이션 테스트 (TEST 6장).
 * 데이터가 들어 있는 M0 스키마 위에 M1 마이그레이션이 적용되고, 기본 권한 데이터가 정확히 한 벌만 생기는지 본다.
 */
class UpgradeFromPreviousSchemaIT {

    private static final String SCHEMA = "kharmine_upgrade_it";
    private static final String PREVIOUS_VERSION = "0004";

    @Test
    void upgradesFromTheM0SchemaAndSeedsBuiltInIamDataOnce() throws Exception {
        String rootUrl = KharmineMySql.jdbcUrl();
        try (Connection root = DriverManager.getConnection(rootUrl, "root", KharmineMySql.password());
                Statement statement = root.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SCHEMA);
            statement.execute("CREATE DATABASE " + SCHEMA);
        }
        String url = rootUrl.replace("/kharmine?", "/" + SCHEMA + "?");

        Flyway previous = Flyway.configure()
                .dataSource(url, "root", KharmineMySql.password())
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion(PREVIOUS_VERSION))
                .load();
        assertThat(previous.migrate().migrationsExecuted).isEqualTo(4);

        try (Connection connection = DriverManager.getConnection(url, "root", KharmineMySql.password());
                Statement statement = connection.createStatement()) {
            // M0 시점에 이미 있던 데이터.
            statement.executeUpdate("""
                    INSERT INTO SPRING_SESSION (PRIMARY_ID, SESSION_ID, CREATION_TIME, LAST_ACCESS_TIME,
                        MAX_INACTIVE_INTERVAL, EXPIRY_TIME)
                    VALUES ('p-1', 's-1', 1, 1, 1800, 1801)
                    """);

            Flyway latest = Flyway.configure()
                    .dataSource(url, "root", KharmineMySql.password())
                    .locations("classpath:db/migration")
                    .load();
            assertThat(latest.migrate().success).isTrue();
            assertThat(latest.migrate().migrationsExecuted).isZero();
            assertThat(latest.validateWithResult().validationSuccessful).isTrue();

            assertThat(count(statement, "SELECT COUNT(*) FROM SPRING_SESSION")).isEqualTo(1);
            assertThat(count(statement, "SELECT COUNT(*) FROM iam_permission")).isEqualTo(27);
            assertThat(count(statement, "SELECT COUNT(*) FROM iam_role WHERE built_in")).isEqualTo(4);
            assertThat(count(statement, "SELECT COUNT(*) FROM user_group WHERE built_in")).isEqualTo(2);
            assertThat(count(statement, "SELECT COUNT(*) FROM iam_guard")).isEqualTo(1);
            assertThat(count(statement, """
                    SELECT COUNT(*) FROM group_role gr
                    JOIN user_group g ON g.id = gr.group_id JOIN iam_role r ON r.id = gr.role_id
                    WHERE (g.code = 'GROUP_MEMBERS' AND r.code = 'USER') OR (g.code = 'GROUP_OPERATORS' AND r.code = 'ADMIN')
                    """)).isEqualTo(2);
            // 역할별 권한 수: USER 16, BATCH_OPERATOR 3, MODERATOR 3, ADMIN 11 (admin SPEC A1).
            assertThat(count(statement, "SELECT COUNT(*) FROM role_permission")).isEqualTo(33);
            // CHECK 제약이 실제로 강제된다.
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> statement.executeUpdate("""
                            INSERT INTO app_user (id, created_at, updated_at, version, nickname_normalized, account_status)
                            VALUES (UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, 'x', 'ACTIVE')
                            """))
                    .isInstanceOf(java.sql.SQLException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> statement.executeUpdate("INSERT INTO iam_guard (singleton_key, version) VALUES ('OTHER', 0)"))
                    .isInstanceOf(java.sql.SQLException.class);
        }
    }

    @Test
    void boardsOfExistingPostsBecomeTags() throws Exception {
        String schema = "kharmine_board_upgrade_it";
        String rootUrl = KharmineMySql.jdbcUrl();
        try (Connection root = DriverManager.getConnection(rootUrl, "root", KharmineMySql.password());
                Statement statement = root.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + schema);
            statement.execute("CREATE DATABASE " + schema);
        }
        String url = rootUrl.replace("/kharmine?", "/" + schema + "?");
        Flyway.configure().dataSource(url, "root", KharmineMySql.password()).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("0086")).load().migrate();
        try (Connection connection = DriverManager.getConnection(url, "root", KharmineMySql.password());
                Statement statement = connection.createStatement()) {
            // 게시판만 볼 것이므로 작성자·종목 행은 만들지 않는다.
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            for (String board : new String[] {"GENERAL", "INSTRUMENT", "THESIS"}) {
                statement.executeUpdate("""
                        INSERT INTO community_post (id, created_at, updated_at, version, author_user_id, public_profile_id,
                            board_type, instrument_id, title, body_markdown, status)
                        VALUES (UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, UUID_TO_BIN(UUID()),
                            UUID_TO_BIN(UUID()), '%s', %s, '%s', '본문', 'VISIBLE')
                        """.formatted(board, board.equals("INSTRUMENT") ? "UUID_TO_BIN(UUID())" : "NULL", board));
            }
            Flyway.configure().dataSource(url, "root", KharmineMySql.password()).locations("classpath:db/migration")
                    .load().migrate();
            assertThat(count(statement, """
                    SELECT COUNT(*) FROM community_post p JOIN community_post_tag t ON t.post_id = p.id
                    WHERE (p.title, t.display_name) IN (('GENERAL', '자유'), ('INSTRUMENT', '종목'), ('THESIS', '투자 논리'))
                    """)).isEqualTo(3);
            assertThat(count(statement, "SELECT COUNT(*) FROM community_post_tag")).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("AT-113 실물 자산이 담긴 적이 있는 기존 포트폴리오는 V0089에서 AI에게 막힌다")
    void portfoliosThatHeldRealAssetsAreMarked() throws Exception {
        String schema = "kharmine_real_upgrade_it";
        String rootUrl = KharmineMySql.jdbcUrl();
        try (Connection root = DriverManager.getConnection(rootUrl, "root", KharmineMySql.password());
                Statement statement = root.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + schema);
            statement.execute("CREATE DATABASE " + schema);
        }
        String url = rootUrl.replace("/kharmine?", "/" + schema + "?");
        Flyway.configure().dataSource(url, "root", KharmineMySql.password()).locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("0088")).load().migrate();
        try (Connection connection = DriverManager.getConnection(url, "root", KharmineMySql.password());
                Statement statement = connection.createStatement()) {
            // 표시만 볼 것이므로 사용자 행은 만들지 않는다.
            statement.execute("SET FOREIGN_KEY_CHECKS = 0");
            statement.execute("SET @owner = UUID_TO_BIN(UUID())");
            for (String kind : new String[] {"REAL", "VIRTUAL"}) {
                statement.execute("SET @account = UUID_TO_BIN(UUID()), @slot = UUID_TO_BIN(UUID()), @portfolio = "
                        + "UUID_TO_BIN(UUID())");
                statement.executeUpdate("""
                        INSERT INTO asset_account (id, created_at, updated_at, version, owner_user_id, name,
                            trade_affects_cash_default, status, kind, ledger_generation)
                        VALUES (@account, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, @owner, '%s', TRUE, 'ACTIVE', '%s', 0)
                        """.formatted(kind, kind));
                statement.executeUpdate("""
                        INSERT INTO asset_slot (id, owner_user_id, account_id, kind, cash_currency, created_at)
                        VALUES (@slot, @owner, @account, 'CASH', 'KRW', UTC_TIMESTAMP(6))
                        """);
                statement.executeUpdate("""
                        INSERT INTO portfolio (id, created_at, updated_at, version, owner_user_id, name, base_currency,
                            status, state_generation)
                        VALUES (@portfolio, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, @owner, '%s', 'KRW', 'DRAFT', 0)
                        """.formatted(kind));
                // 이미 끝난 배정이다.
                statement.executeUpdate("""
                        INSERT INTO portfolio_allocation (id, created_at, updated_at, version, owner_user_id,
                            portfolio_id, asset_slot_id, valid_from, valid_to)
                        VALUES (UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, @owner, @portfolio, @slot,
                            '2026-01-01', '2026-01-02')
                        """);
            }
            Flyway.configure().dataSource(url, "root", KharmineMySql.password()).locations("classpath:db/migration")
                    .load().migrate();
            assertThat(count(statement, "SELECT COUNT(*) FROM portfolio WHERE held_real_assets AND name = 'REAL'"))
                    .isEqualTo(1);
            assertThat(count(statement, "SELECT COUNT(*) FROM portfolio WHERE held_real_assets")).isEqualTo(1);
        }
    }

    private static int count(Statement statement, String sql) throws Exception {
        try (ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
