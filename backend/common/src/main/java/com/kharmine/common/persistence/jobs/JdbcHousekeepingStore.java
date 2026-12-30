package com.kharmine.common.persistence.jobs;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.jobs.HousekeepingService;
import com.kharmine.common.application.jobs.HousekeepingService.AccountRef;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 야간 정리가 쓰는 조회·삭제 (DB 9.1 정리 규칙). */
@Repository
class JdbcHousekeepingStore implements HousekeepingService.Store {

    private final JdbcClient jdbc;

    JdbcHousekeepingStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<AccountRef> accountsAfter(UUID after, int limit) {
        return jdbc.sql("SELECT id, owner_user_id FROM asset_account WHERE id > ? ORDER BY id LIMIT ?")
                .params(after == null ? new byte[0] : bytes(after), limit)
                .query((rs, n) -> new AccountRef(uuid(rs, "id"), uuid(rs, "owner_user_id")))
                .list();
    }

    @Override
    public List<UUID> purgeableRequests(ExecutionMode mode, Instant finishedBefore, int limit) {
        return jdbc.sql("""
                        SELECT r.id FROM job_request r
                        WHERE r.execution_mode = ? AND r.updated_at < ?
                          AND r.status IN ('SUCCEEDED', 'PARTIAL_FAILED', 'FAILED', 'STOPPED', 'CANCELLED')
                          AND NOT EXISTS (SELECT 1 FROM job_task t WHERE t.job_request_id = r.id
                                          AND t.status IN ('QUEUED', 'RUNNING', 'RECOVERY_REQUIRED'))
                          AND NOT EXISTS (SELECT 1 FROM account_deletion_request d WHERE d.job_request_id = r.id
                                          AND d.status <> 'COMPLETED')
                        ORDER BY r.updated_at LIMIT ?
                        """)
                .params(mode.name(), utc(finishedBefore), limit)
                .query((rs, n) -> uuid(rs, "id"))
                .list();
    }

    @Override
    public List<Long> batchExecutionIds(Collection<UUID> requestIds) {
        return jdbc.sql("""
                        SELECT a.batch_job_execution_id FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id IN (:ids) AND a.batch_job_execution_id IS NOT NULL
                        """)
                .param("ids", bytes(requestIds))
                .query(Long.class)
                .list();
    }

    @Override
    public void deleteRequests(Collection<UUID> requestIds) {
        for (String sql : new String[] {
            "UPDATE account_deletion_request SET job_request_id = NULL WHERE job_request_id IN (:ids)",
            "DELETE FROM job_schedule_firing WHERE job_request_id IN (:ids)",
            "DELETE FROM job_operation WHERE job_request_id IN (:ids)",
            "DELETE a FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id WHERE t.job_request_id IN (:ids)",
            "DELETE FROM job_task WHERE job_request_id IN (:ids)",
            "DELETE FROM job_request WHERE id IN (:ids)"
        }) {
            jdbc.sql(sql).param("ids", bytes(requestIds)).update();
        }
    }

    @Override
    public int deleteExpiredTokens(Instant now) {
        // 회원 토큰과 운영자 토큰(ADR 0039)을 함께 치운다.
        return jdbc.sql("DELETE FROM verification_token WHERE expires_at <= ?").param(utc(now)).update()
                + jdbc.sql("DELETE FROM operator_password_token WHERE expires_at <= ?").param(utc(now)).update();
    }

    @Override
    public int deleteStaleSessionActivities(Instant now, Instant authenticatedBefore) {
        return jdbc.sql("""
                        DELETE a FROM user_session_activity a
                        LEFT JOIN SPRING_SESSION s ON s.SESSION_ID = a.framework_session_ref
                        WHERE a.authenticated_at < ? AND (s.PRIMARY_ID IS NULL OR a.absolute_expires_at <= ?)
                        """)
                .params(utc(authenticatedBefore), utc(now))
                .update()
                + jdbc.sql("""
                                DELETE a FROM operator_session_activity a
                                LEFT JOIN SPRING_SESSION s ON s.SESSION_ID = a.framework_session_ref
                                WHERE a.authenticated_at < ? AND (s.PRIMARY_ID IS NULL OR a.absolute_expires_at <= ?)
                                """)
                        .params(utc(authenticatedBefore), utc(now))
                        .update();
    }
}
