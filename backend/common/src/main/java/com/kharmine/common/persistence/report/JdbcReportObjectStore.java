package com.kharmine.common.persistence.report;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.utc;

import com.kharmine.common.application.report.ReportObjects;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code report_object}: 리포트 본문 파일의 상태 추적 (DB 6장·6.1). */
@Repository
class JdbcReportObjectStore implements ReportObjects.Store {

    private final JdbcClient jdbc;

    JdbcReportObjectStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insertPending(String objectKey, UUID ownerUserId, String sha256, int byteSize, Instant now) {
        jdbc.sql("""
                        INSERT INTO report_object (object_key, owner_user_id, sha256, byte_size, status, created_at)
                        VALUES (?, ?, ?, ?, 'PENDING', ?)
                        """)
                .params(objectKey, bytes(ownerUserId), sha256, byteSize, utc(now))
                .update();
    }

    @Override
    public void attach(String objectKey, Instant now) {
        int updated = jdbc.sql("""
                        UPDATE report_object SET status = 'ATTACHED', attached_at = ?
                        WHERE object_key = ? AND status = 'PENDING'
                        """)
                .params(utc(now), objectKey)
                .update();
        if (updated != 1) {
            // 정리 작업이 먼저 지웠거나 예약 없이 연결하려는 경우다. 파일 없는 발행본을 만들지 않는다.
            throw new IllegalStateException("Report object is not pending");
        }
    }

    @Override
    public void markDeletePending(List<String> objectKeys, Instant deleteAfter) {
        jdbc.sql("""
                        UPDATE report_object SET status = 'DELETE_PENDING', delete_after = :after
                        WHERE object_key IN (:keys) AND status = 'ATTACHED'
                        """)
                .param("after", utc(deleteAfter))
                .param("keys", objectKeys)
                .update();
    }

    @Override
    public void markDeletePendingOfOwner(UUID ownerUserId, Instant deleteAfter) {
        jdbc.sql("""
                        UPDATE report_object SET status = 'DELETE_PENDING', delete_after = ?
                        WHERE owner_user_id = ? AND status IN ('PENDING', 'ATTACHED')
                        """)
                .params(utc(deleteAfter), bytes(ownerUserId))
                .update();
    }

    @Override
    public List<String> collectable(Instant now, Instant pendingBefore, int limit) {
        return jdbc.sql("""
                        SELECT object_key FROM report_object
                        WHERE (status = 'DELETE_PENDING' AND delete_after <= ?)
                           OR (status = 'PENDING' AND created_at < ?)
                        ORDER BY created_at LIMIT ?
                        """)
                .params(utc(now), utc(pendingBefore), limit)
                .query(String.class)
                .list();
    }

    @Override
    public boolean markDeleted(String objectKey, Instant now) {
        return jdbc.sql("""
                        UPDATE report_object SET status = 'DELETED', deleted_at = ?
                        WHERE object_key = ? AND status IN ('DELETE_PENDING', 'PENDING')
                        """)
                .params(utc(now), objectKey)
                .update() == 1;
    }
}
