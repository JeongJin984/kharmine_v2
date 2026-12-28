package com.kharmine.common.persistence;

import com.kharmine.common.application.support.Idempotency;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * idempotency_record (DB 9.1). 같은 키를 동시에 넣으면 고유 제약 때문에 뒤 요청이 앞 요청의 커밋을 기다린다.
 *
 * <p>잠금 순서 주의: 없는 키를 먼저 DELETE하거나, 중복을 확인한 뒤 배타 잠금(FOR UPDATE)으로 읽으면
 * 동시 요청끼리 교착이 난다. 그래서 넣기는 INSERT IGNORE 한 문장이고, 중복일 때는 공유 잠금(FOR SHARE)으로 읽는다.
 */
@Repository
class JdbcIdempotencyStore implements Idempotency.Store {

    private final JdbcClient jdbc;

    JdbcIdempotencyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean tryInsert(
            String actorScope, String method, String route, String key, String requestHash, Instant expiresAt) {
        return jdbc.sql("""
                        INSERT IGNORE INTO idempotency_record (actor_scope, method, route, idempotency_key,
                            request_hash, result_ref, expires_at)
                        VALUES (?, ?, ?, ?, ?, NULL, ?)
                        """)
                .params(actorScope, method, route, key, requestHash, utc(expiresAt))
                .update() == 1;
    }

    @Override
    public Optional<Existing> find(String actorScope, String method, String route, String key) {
        // 잠금 읽기: 트랜잭션 스냅샷이 아니라 방금 커밋된 값을 본다. 공유 잠금이라 동시 재요청끼리 막지 않는다.
        return jdbc.sql("""
                        SELECT request_hash, result_ref, expires_at FROM idempotency_record
                        WHERE actor_scope = ? AND method = ? AND route = ? AND idempotency_key = ? FOR SHARE
                        """)
                .params(actorScope, method, route, key)
                .query((rs, rowNum) -> new Existing(
                        rs.getString("request_hash"),
                        rs.getString("result_ref"),
                        rs.getObject("expires_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)))
                .optional();
    }

    @Override
    public boolean replaceExpired(
            String actorScope, String method, String route, String key, String requestHash, Instant now,
            Instant expiresAt) {
        return jdbc.sql("""
                        UPDATE idempotency_record SET request_hash = ?, result_ref = NULL, expires_at = ?
                        WHERE actor_scope = ? AND method = ? AND route = ? AND idempotency_key = ? AND expires_at <= ?
                        """)
                .params(requestHash, utc(expiresAt), actorScope, method, route, key, utc(now))
                .update() == 1;
    }

    @Override
    public void saveResult(String actorScope, String method, String route, String key, String resultRef) {
        jdbc.sql("""
                        UPDATE idempotency_record SET result_ref = ?
                        WHERE actor_scope = ? AND method = ? AND route = ? AND idempotency_key = ?
                        """)
                .params(resultRef, actorScope, method, route, key)
                .update();
    }

    @Override
    public int deleteExpired(Instant now) {
        return jdbc.sql("DELETE FROM idempotency_record WHERE expires_at <= ?").param(utc(now)).update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
