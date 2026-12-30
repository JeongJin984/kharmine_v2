package com.kharmine.common.persistence.operator;

import com.kharmine.common.application.operator.OperatorAccountStore;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.identity.OperatorAccount;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** operator_account와 operator_password_token (ADR 0039). 회원 표(app_user)는 읽지도 쓰지도 않는다. */
@Repository
class JdbcOperatorAccountStore implements OperatorAccountStore {

    private static final String ACCOUNT = """
            SELECT id, email, email_normalized, password_hash, name, account_status, authorization_version,
                   last_login_at, created_at
            FROM operator_account
            """;

    private static final String ROW = """
            SELECT o.id, o.name, o.email, o.account_status, o.last_login_at, o.created_at,
                   (SELECT GROUP_CONCAT(g.code ORDER BY g.code SEPARATOR ',')
                      FROM operator_group_member m JOIN user_group g ON g.id = m.group_id
                     WHERE m.operator_id = o.id) AS group_codes,
                   EXISTS (SELECT 1 FROM operator_mfa f WHERE f.operator_id = o.id) AS mfa_enrolled
            FROM operator_account o
            """;

    private final JdbcClient jdbc;

    JdbcOperatorAccountStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<OperatorAccount> findById(UUID id) {
        return jdbc.sql(ACCOUNT + " WHERE id = ?").param(bytes(id)).query(JdbcOperatorAccountStore::account)
                .optional();
    }

    @Override
    public Optional<OperatorAccount> findByEmailNormalized(String emailNormalized) {
        return jdbc.sql(ACCOUNT + " WHERE email_normalized = ?").param(emailNormalized)
                .query(JdbcOperatorAccountStore::account).optional();
    }

    @Override
    public List<OperatorRow> list() {
        return jdbc.sql(ROW + " ORDER BY o.name, o.id").query(JdbcOperatorAccountStore::row).list();
    }

    @Override
    public Optional<OperatorRow> row(UUID id) {
        return jdbc.sql(ROW + " WHERE o.id = ?").param(bytes(id)).query(JdbcOperatorAccountStore::row).optional();
    }

    @Override
    public OperatorAccount insert(
            UUID id, EmailAddress email, String passwordHash, String name, AccountStatus status, Instant now) {
        jdbc.sql("""
                        INSERT INTO operator_account (id, created_at, updated_at, version, email, email_normalized,
                            password_hash, name, account_status)
                        VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(id), utc(now), utc(now), email.value(), email.normalized(), passwordHash, name,
                        status.name())
                .update();
        return findById(id).orElseThrow();
    }

    @Override
    public void changeStatus(UUID id, AccountStatus status, Instant now) {
        jdbc.sql("""
                        UPDATE operator_account
                        SET account_status = ?, authorization_version = authorization_version + 1,
                            version = version + 1, updated_at = ?
                        WHERE id = ?
                        """)
                .params(status.name(), utc(now), bytes(id))
                .update();
    }

    @Override
    public void changePasswordHash(UUID id, String passwordHash, Instant now) {
        jdbc.sql("UPDATE operator_account SET password_hash = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(passwordHash, utc(now), bytes(id))
                .update();
    }

    @Override
    public void recordLogin(UUID id, Instant at) {
        jdbc.sql("UPDATE operator_account SET last_login_at = ? WHERE id = ?").params(utc(at), bytes(id)).update();
    }

    @Override
    public void insertToken(UUID id, UUID operatorId, String tokenHash, Instant expiresAt, Instant createdAt) {
        jdbc.sql("""
                        INSERT INTO operator_password_token (id, operator_id, token_hash, expires_at, created_at)
                        VALUES (?, ?, ?, ?, ?)
                        """)
                .params(bytes(id), bytes(operatorId), tokenHash, utc(expiresAt), utc(createdAt))
                .update();
    }

    @Override
    public Optional<TokenRow> findTokenByHashForUpdate(String tokenHash) {
        return jdbc.sql("""
                        SELECT id, operator_id, expires_at, consumed_at FROM operator_password_token
                        WHERE token_hash = ? FOR UPDATE
                        """)
                .param(tokenHash)
                .query((rs, n) -> new TokenRow(
                        UuidV7.fromBytes(rs.getBytes("id")), UuidV7.fromBytes(rs.getBytes("operator_id")),
                        instant(rs, "expires_at"), instant(rs, "consumed_at")))
                .optional();
    }

    @Override
    public void markTokenConsumed(UUID id, Instant at) {
        jdbc.sql("UPDATE operator_password_token SET consumed_at = ? WHERE id = ?").params(utc(at), bytes(id))
                .update();
    }

    @Override
    public void consumeAllUnusedTokens(UUID operatorId, Instant at) {
        jdbc.sql("UPDATE operator_password_token SET consumed_at = ? WHERE operator_id = ? AND consumed_at IS NULL")
                .params(utc(at), bytes(operatorId))
                .update();
    }

    private static OperatorAccount account(ResultSet rs, int rowNum) throws SQLException {
        return new OperatorAccount(
                UuidV7.fromBytes(rs.getBytes("id")), rs.getString("email"), rs.getString("email_normalized"),
                rs.getString("password_hash"), rs.getString("name"),
                AccountStatus.valueOf(rs.getString("account_status")), rs.getInt("authorization_version"),
                instant(rs, "last_login_at"), instant(rs, "created_at"));
    }

    private static OperatorRow row(ResultSet rs, int rowNum) throws SQLException {
        String codes = rs.getString("group_codes");
        return new OperatorRow(
                UuidV7.fromBytes(rs.getBytes("id")), rs.getString("name"), rs.getString("email"),
                AccountStatus.valueOf(rs.getString("account_status")),
                codes == null || codes.isEmpty() ? List.of() : Arrays.asList(codes.split(",")),
                rs.getBoolean("mfa_enrolled"), instant(rs, "last_login_at"), instant(rs, "created_at"));
    }

    private static byte[] bytes(UUID id) {
        return UuidV7.toBytes(id);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
