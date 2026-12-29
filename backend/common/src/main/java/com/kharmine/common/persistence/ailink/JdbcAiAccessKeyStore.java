package com.kharmine.common.persistence.ailink;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.ailink.AiAccessKeyService.KeyRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAiAccessKeyStore implements AiAccessKeyService.Store {

    private static final String SELECT =
            "SELECT id, user_id, name, key_hint, created_at, expires_at, last_used_at FROM ai_access_key ";

    private final JdbcClient jdbc;

    JdbcAiAccessKeyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(KeyRow row, String keyHash) {
        jdbc.sql("""
                        INSERT INTO ai_access_key (id, user_id, name, key_hash, key_hint, created_at, expires_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(row.id()), bytes(row.userId()), row.name(), keyHash, row.hint(), utc(row.createdAt()),
                        utc(row.expiresAt()))
                .update();
    }

    @Override
    public List<KeyRow> findByUser(UUID userId) {
        return jdbc.sql(SELECT + "WHERE user_id = ? ORDER BY created_at DESC, id DESC")
                .param(bytes(userId)).query(JdbcAiAccessKeyStore::row).list();
    }

    @Override
    public Optional<KeyRow> findByHash(String keyHash) {
        return jdbc.sql(SELECT + "WHERE key_hash = ?").param(keyHash).query(JdbcAiAccessKeyStore::row).optional();
    }

    @Override
    public void touch(UUID id, Instant at) {
        jdbc.sql("UPDATE ai_access_key SET last_used_at = ? WHERE id = ?").params(utc(at), bytes(id)).update();
    }

    @Override
    public boolean delete(UUID id, UUID userId) {
        return jdbc.sql("DELETE FROM ai_access_key WHERE id = ? AND user_id = ?")
                .params(bytes(id), bytes(userId)).update() == 1;
    }

    @Override
    public void deleteAllOfUser(UUID userId) {
        jdbc.sql("DELETE FROM ai_access_key WHERE user_id = ?").param(bytes(userId)).update();
    }

    private static KeyRow row(ResultSet rs, int n) throws SQLException {
        return new KeyRow(
                uuid(rs, "id"), uuid(rs, "user_id"), rs.getString("name"), rs.getString("key_hint"),
                instant(rs, "created_at"), instant(rs, "expires_at"),
                rs.getTimestamp("last_used_at") == null ? null : instant(rs, "last_used_at"));
    }
}
