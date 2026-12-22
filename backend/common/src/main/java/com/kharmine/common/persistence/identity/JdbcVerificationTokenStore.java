package com.kharmine.common.persistence.identity;

import com.kharmine.common.application.identity.VerificationTokenStore;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.identity.TokenPurpose;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcVerificationTokenStore implements VerificationTokenStore {

    private final JdbcClient jdbc;

    JdbcVerificationTokenStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(
            UUID id, UUID userId, TokenPurpose purpose, String tokenHash, Instant expiresAt, Instant createdAt) {
        jdbc.sql("""
                        INSERT INTO verification_token (id, user_id, purpose, token_hash, expires_at, created_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .params(UuidV7.toBytes(id), UuidV7.toBytes(userId), purpose.name(), tokenHash, utc(expiresAt),
                        utc(createdAt))
                .update();
    }

    @Override
    public Optional<TokenRow> findByHashForUpdate(String tokenHash) {
        return jdbc.sql("""
                        SELECT id, user_id, purpose, expires_at, consumed_at
                        FROM verification_token WHERE token_hash = ? FOR UPDATE
                        """)
                .param(tokenHash)
                .query((rs, rowNum) -> {
                    LocalDateTime consumed = rs.getObject("consumed_at", LocalDateTime.class);
                    return new TokenRow(
                            UuidV7.fromBytes(rs.getBytes("id")),
                            UuidV7.fromBytes(rs.getBytes("user_id")),
                            TokenPurpose.valueOf(rs.getString("purpose")),
                            rs.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            consumed == null ? null : consumed.toInstant(ZoneOffset.UTC));
                })
                .optional();
    }

    @Override
    public void markConsumed(UUID id, Instant at) {
        jdbc.sql("UPDATE verification_token SET consumed_at = ? WHERE id = ? AND consumed_at IS NULL")
                .params(utc(at), UuidV7.toBytes(id))
                .update();
    }

    @Override
    public void consumeAllUnused(UUID userId, TokenPurpose purpose, Instant at) {
        jdbc.sql("""
                        UPDATE verification_token SET consumed_at = ?
                        WHERE user_id = ? AND purpose = ? AND consumed_at IS NULL
                        """)
                .params(utc(at), UuidV7.toBytes(userId), purpose.name())
                .update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
