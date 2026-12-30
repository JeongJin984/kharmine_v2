package com.kharmine.common.persistence.identity;

import com.kharmine.common.application.identity.MfaStore;
import com.kharmine.common.domain.id.UuidV7;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcMfaStore implements MfaStore {

    private final JdbcClient jdbc;

    JdbcMfaStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean isEnrolled(UUID userId) {
        return findSecret(userId).isPresent();
    }

    @Override
    public Optional<byte[]> findSecret(UUID userId) {
        return jdbc.sql("SELECT secret_ciphertext FROM operator_mfa WHERE operator_id = ?")
                .param(UuidV7.toBytes(userId))
                .query(byte[].class)
                .optional();
    }

    @Override
    public boolean insert(
            UUID userId, byte[] secretCiphertext, long usedStep, List<String> recoveryCodeHashes, Instant at) {
        byte[] user = UuidV7.toBytes(userId);
        try {
            jdbc.sql("""
                            INSERT INTO operator_mfa (operator_id, secret_ciphertext, last_used_step, enrolled_at)
                            VALUES (?, ?, ?, ?)
                            """)
                    .params(user, secretCiphertext, usedStep, utc(at))
                    .update();
        } catch (DuplicateKeyException e) {
            return false;
        }
        for (String hash : recoveryCodeHashes) {
            jdbc.sql("INSERT INTO operator_mfa_recovery_code (operator_id, code_hash) VALUES (?, ?)")
                    .params(user, hash)
                    .update();
        }
        return true;
    }

    @Override
    public boolean delete(UUID userId) {
        // 복구 코드는 외래 키(ON DELETE CASCADE)로 함께 지워진다.
        return jdbc.sql("DELETE FROM operator_mfa WHERE operator_id = ?").param(UuidV7.toBytes(userId)).update() > 0;
    }

    @Override
    public boolean consumeStep(UUID userId, long step) {
        return jdbc.sql("UPDATE operator_mfa SET last_used_step = ? WHERE operator_id = ? AND last_used_step < ?")
                .params(step, UuidV7.toBytes(userId), step)
                .update() == 1;
    }

    @Override
    public boolean consumeRecoveryCode(UUID userId, String codeHash, Instant at) {
        return jdbc.sql("""
                        UPDATE operator_mfa_recovery_code SET used_at = ?
                        WHERE operator_id = ? AND code_hash = ? AND used_at IS NULL
                        """)
                .params(utc(at), UuidV7.toBytes(userId), codeHash)
                .update() == 1;
    }

    @Override
    public int unusedRecoveryCodes(UUID userId) {
        return jdbc.sql("SELECT COUNT(*) FROM operator_mfa_recovery_code WHERE operator_id = ? AND used_at IS NULL")
                .param(UuidV7.toBytes(userId))
                .query(Integer.class)
                .single();
    }

    private static LocalDateTime utc(Instant at) {
        return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}
