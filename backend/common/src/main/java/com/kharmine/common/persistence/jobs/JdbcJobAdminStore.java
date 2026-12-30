package com.kharmine.common.persistence.jobs;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.admin.AdminQueries.Page;
import com.kharmine.common.application.jobs.JobAdminStore;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcJobAdminStore implements JobAdminStore {

    private static final int MAX_PAGE_SIZE = 100;

    /** 대상별 마지막 시도의 건수를 더한다(재시작한 대상은 마지막 실행 결과가 기준). */
    private static final String REQUEST_COLUMNS = """
            SELECT r.id, r.job_type, r.status, r.trigger_source, r.execution_mode, r.actor_type,
                   COALESCE(r.actor_operator_id, r.actor_user_id) AS actor_user_id,
                   COALESCE(op.name, p.nickname) AS actor_nickname, r.reason, r.dry_run, r.created_at, r.updated_at, r.source_request_id,
                   (SELECT COUNT(*) FROM job_task t WHERE t.job_request_id = r.id) AS task_count,
                   (SELECT COUNT(*) FROM job_task t WHERE t.job_request_id = r.id AND t.status IN
                       ('SUCCEEDED', 'PARTIAL_FAILED', 'FAILED', 'STOPPED', 'CANCELLED',
                        'RECOVERY_REQUIRED')) AS finished_count,
                   (SELECT COUNT(*) FROM job_operation o WHERE o.job_request_id = r.id AND o.operation = 'RESTART')
                       AS restart_count,
                   COALESCE((SELECT SUM(JSON_EXTRACT(a.counts, '$.target')) FROM job_task t JOIN job_task_attempt a
                       ON a.task_id = t.id AND a.attempt_no = (SELECT MAX(x.attempt_no) FROM job_task_attempt x
                       WHERE x.task_id = t.id) WHERE t.job_request_id = r.id), 0) AS target_count,
                   COALESCE((SELECT SUM(JSON_EXTRACT(a.counts, '$.success')) FROM job_task t JOIN job_task_attempt a
                       ON a.task_id = t.id AND a.attempt_no = (SELECT MAX(x.attempt_no) FROM job_task_attempt x
                       WHERE x.task_id = t.id) WHERE t.job_request_id = r.id), 0) AS success_count,
                   COALESCE((SELECT SUM(JSON_EXTRACT(a.counts, '$.failed')) FROM job_task t JOIN job_task_attempt a
                       ON a.task_id = t.id AND a.attempt_no = (SELECT MAX(x.attempt_no) FROM job_task_attempt x
                       WHERE x.task_id = t.id) WHERE t.job_request_id = r.id), 0) AS failed_count,
                   COALESCE((SELECT SUM(JSON_EXTRACT(a.counts, '$.skipped')) FROM job_task t JOIN job_task_attempt a
                       ON a.task_id = t.id AND a.attempt_no = (SELECT MAX(x.attempt_no) FROM job_task_attempt x
                       WHERE x.task_id = t.id) WHERE t.job_request_id = r.id), 0) AS skipped_count
            FROM job_request r
            LEFT JOIN public_profile p ON p.user_id = r.actor_user_id
            LEFT JOIN operator_account op ON op.id = r.actor_operator_id
            """;

    private final JdbcClient jdbc;

    JdbcJobAdminStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Page<RequestRow> requests(RequestFilter filter, int page, int size) {
        int limit = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (filter.type() != null) {
            where.append(" AND r.job_type = ?");
            params.add(filter.type().name());
        } else if (!filter.includePriceRefresh()) {
            // 화면 갱신은 양이 많아 기본으로 숨긴다(admin SPEC A6).
            where.append(" AND r.job_type <> 'PRICE_REFRESH'");
        }
        if (filter.status() != null) {
            where.append(" AND r.status = ?");
            params.add(filter.status().name());
        }
        if (filter.trigger() != null) {
            where.append(" AND r.trigger_source = ?");
            params.add(filter.trigger().name());
        }
        if (filter.from() != null) {
            where.append(" AND r.created_at >= ?");
            params.add(utc(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" AND r.created_at < ?");
            params.add(utc(filter.to()));
        }
        params.add(limit + 1);
        params.add((Math.max(page, 1) - 1) * limit);
        List<RequestRow> rows = jdbc.sql(REQUEST_COLUMNS + where + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?")
                .params(params)
                .query(JdbcJobAdminStore::request)
                .list();
        boolean hasNext = rows.size() > limit;
        return new Page<>(hasNext ? rows.subList(0, limit) : rows, Math.max(page, 1), limit, hasNext);
    }

    @Override
    public Optional<RequestDetail> request(UUID requestId) {
        Optional<RequestRow> row = jdbc.sql(REQUEST_COLUMNS + " WHERE r.id = ?")
                .param(bytes(requestId))
                .query(JdbcJobAdminStore::request)
                .optional();
        if (row.isEmpty()) {
            return Optional.empty();
        }
        String frozen = jdbc.sql("SELECT CAST(frozen_parameters AS CHAR) FROM job_request WHERE id = ?")
                .param(bytes(requestId)).query(String.class).optional().orElse(null);
        Map<UUID, List<AttemptRow>> attempts = new LinkedHashMap<>();
        jdbc.sql("""
                        SELECT a.task_id, a.attempt_no, a.batch_job_execution_id,
                               CAST(JSON_EXTRACT(a.counts, '$.target') AS SIGNED) AS c_target,
                               CAST(JSON_EXTRACT(a.counts, '$.success') AS SIGNED) AS c_success,
                               CAST(JSON_EXTRACT(a.counts, '$.failed') AS SIGNED) AS c_failed,
                               CAST(JSON_EXTRACT(a.counts, '$.skipped') AS SIGNED) AS c_skipped,
                               a.error_code, a.started_at, a.ended_at
                        FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id = ?
                        ORDER BY a.task_id, a.attempt_no
                        """)
                .param(bytes(requestId))
                .query((rs, n) -> {
                    Long execution = rs.getObject("batch_job_execution_id", Long.class);
                    attempts.computeIfAbsent(uuid(rs, "task_id"), id -> new ArrayList<>()).add(new AttemptRow(
                            rs.getInt("attempt_no"), execution, integer(rs, "c_target"),
                            integer(rs, "c_success"), integer(rs, "c_failed"), integer(rs, "c_skipped"),
                            rs.getString("error_code"), instant(rs, "started_at"), instant(rs, "ended_at")));
                    return null;
                })
                .list();
        List<TaskRow> tasks = jdbc.sql("""
                        SELECT id, target_type, target_id, target_key, status FROM job_task
                        WHERE job_request_id = ? ORDER BY created_at, id
                        """)
                .param(bytes(requestId))
                .query((rs, n) -> new TaskRow(
                        uuid(rs, "id"), rs.getString("target_type"), uuid(rs, "target_id"), rs.getString("target_key"),
                        JobStatus.valueOf(rs.getString("status")), attempts.getOrDefault(uuid(rs, "id"), List.of())))
                .list();
        List<OperationRow> operations = jdbc.sql("""
                        SELECT o.operation, COALESCE(op.name, p.nickname) AS nickname, o.reason, o.created_at
                        FROM job_operation o
                        LEFT JOIN public_profile p ON p.user_id = o.actor_user_id
                        LEFT JOIN operator_account op ON op.id = o.actor_operator_id
                        WHERE o.job_request_id = ? ORDER BY o.created_at, o.id
                        """)
                .param(bytes(requestId))
                .query((rs, n) -> new OperationRow(
                        rs.getString("operation"), rs.getString("nickname"), rs.getString("reason"),
                        instant(rs, "created_at")))
                .list();
        return Optional.of(new RequestDetail(row.get(), frozen, tasks, operations));
    }

    @Override
    public Optional<RequestRow> lockRequest(UUID requestId) {
        boolean exists = jdbc.sql("SELECT id FROM job_request WHERE id = ? FOR UPDATE")
                .param(bytes(requestId)).query(byte[].class).optional().isPresent();
        if (!exists) {
            return Optional.empty();
        }
        return jdbc.sql(REQUEST_COLUMNS + " WHERE r.id = ?").param(bytes(requestId))
                .query(JdbcJobAdminStore::request).optional();
    }

    @Override
    public boolean hasActiveRequest(JobType type) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM job_request
                        WHERE job_type = ? AND status IN ('QUEUED', 'RUNNING', 'STOP_REQUESTED')
                        """)
                .param(type.name())
                .query(Integer.class)
                .single() > 0;
    }

    @Override
    @Transactional
    public int requeueFailedTasks(UUID requestId, Instant now) {
        int requeued = jdbc.sql("""
                        UPDATE job_task SET status = 'QUEUED', claimed_by = NULL, claimed_until = NULL,
                            version = version + 1, updated_at = ?
                        WHERE job_request_id = ? AND status IN ('FAILED', 'STOPPED', 'RECOVERY_REQUIRED')
                        """)
                .params(utc(now), bytes(requestId))
                .update();
        if (requeued > 0) {
            jdbc.sql("UPDATE job_request SET status = 'QUEUED', version = version + 1, updated_at = ? WHERE id = ?")
                    .params(utc(now), bytes(requestId))
                    .update();
        }
        return requeued;
    }

    @Override
    @Transactional
    public void requestStop(UUID requestId, Instant now) {
        jdbc.sql("""
                        UPDATE job_task SET status = 'STOPPED', version = version + 1, updated_at = ?
                        WHERE job_request_id = ? AND status = 'QUEUED'
                        """)
                .params(utc(now), bytes(requestId))
                .update();
        boolean running = jdbc.sql("SELECT COUNT(*) FROM job_task WHERE job_request_id = ? AND status = 'RUNNING'")
                .param(bytes(requestId)).query(Integer.class).single() > 0;
        jdbc.sql("UPDATE job_request SET status = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(running ? "STOP_REQUESTED" : "STOPPED", utc(now), bytes(requestId))
                .update();
    }

    @Override
    @Transactional
    public void cancel(UUID requestId, Instant now) {
        jdbc.sql("""
                        UPDATE job_task SET status = 'CANCELLED', version = version + 1, updated_at = ?
                        WHERE job_request_id = ? AND status = 'QUEUED'
                        """)
                .params(utc(now), bytes(requestId))
                .update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED', version = version + 1, updated_at = ? WHERE id = ?")
                .params(utc(now), bytes(requestId))
                .update();
    }

    @Override
    public boolean hasStartedTasks(UUID requestId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id = ?
                        """)
                .param(bytes(requestId))
                .query(Integer.class)
                .single() > 0;
    }

    @Override
    public void insertOperation(UUID id, UUID requestId, String operation, UUID actorUserId, String reason, Instant now) {
        jdbc.sql("""
                        INSERT INTO job_operation (id, job_request_id, operation, actor_operator_id, reason, created_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)
                .params(bytes(id), bytes(requestId), operation, bytes(actorUserId), reason, utc(now))
                .update();
    }

    @Override
    public List<StopTarget> stopTargets(String workerId) {
        return jdbc.sql("""
                        SELECT t.id, (SELECT a.batch_job_execution_id FROM job_task_attempt a WHERE a.task_id = t.id
                                      ORDER BY a.attempt_no DESC LIMIT 1) AS execution_id
                        FROM job_task t JOIN job_request r ON r.id = t.job_request_id
                        WHERE t.claimed_by = ? AND t.status = 'RUNNING' AND r.status = 'STOP_REQUESTED'
                        """)
                .param(workerId)
                .query((rs, n) -> new StopTarget(uuid(rs, "id"), rs.getObject("execution_id", Long.class)))
                .list();
    }

    @Override
    public int countProblemRequestsSince(Instant since) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM job_request
                        WHERE status IN ('FAILED', 'PARTIAL_FAILED', 'RECOVERY_REQUIRED') AND updated_at >= ?
                          AND job_type <> 'PRICE_REFRESH'
                        """)
                .param(utc(since))
                .query(Integer.class)
                .single();
    }

    @Override
    public int countActiveRequests() {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM job_request
                        WHERE status IN ('QUEUED', 'RUNNING', 'STOP_REQUESTED') AND job_type <> 'PRICE_REFRESH'
                        """)
                .query(Integer.class)
                .single();
    }

    @Override
    public java.util.Set<UUID> existingInstrumentIds(java.util.Set<UUID> instrumentIds) {
        return ids("SELECT id FROM instrument WHERE id IN (:ids)", instrumentIds);
    }

    @Override
    public java.util.Set<String> foreignCurrenciesOf(java.util.Set<UUID> instrumentIds) {
        if (instrumentIds.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.TreeSet<>(jdbc.sql("SELECT DISTINCT currency FROM instrument WHERE id IN (:ids) AND currency <> 'KRW'")
                .param("ids", instrumentIds.stream().map(id -> bytes(id)).toList())
                .query(String.class)
                .list());
    }

    @Override
    public java.util.Set<UUID> existingPortfolioIds(java.util.Set<UUID> portfolioIds) {
        return ids("SELECT id FROM portfolio WHERE id IN (:ids)", portfolioIds);
    }

    @Override
    public java.util.Set<UUID> existingUserIds(java.util.Set<UUID> userIds) {
        return ids("SELECT id FROM app_user WHERE id IN (:ids)", userIds);
    }

    private java.util.Set<UUID> ids(String sql, java.util.Set<UUID> values) {
        if (values.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(jdbc.sql(sql)
                .param("ids", values.stream().map(id -> bytes(id)).toList())
                .query((rs, n) -> uuid(rs, "id"))
                .list());
    }

    private static Integer integer(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static RequestRow request(ResultSet rs, int rowNum) throws SQLException {
        return new RequestRow(
                uuid(rs, "id"),
                JobType.valueOf(rs.getString("job_type")),
                JobStatus.valueOf(rs.getString("status")),
                TriggerSource.valueOf(rs.getString("trigger_source")),
                ExecutionMode.valueOf(rs.getString("execution_mode")),
                rs.getString("actor_type"),
                uuid(rs, "actor_user_id"),
                rs.getString("actor_nickname"),
                rs.getString("reason"),
                rs.getBoolean("dry_run"),
                instant(rs, "created_at"),
                instant(rs, "updated_at"),
                rs.getInt("task_count"),
                rs.getInt("finished_count"),
                rs.getInt("target_count"),
                rs.getInt("success_count"),
                rs.getInt("failed_count"),
                rs.getInt("skipped_count"),
                rs.getInt("restart_count"),
                uuid(rs, "source_request_id"));
    }
}
