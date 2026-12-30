package com.kharmine.common.persistence.jobs;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link JobQueue}의 MySQL 구현. claim은 {@code SELECT … FOR UPDATE SKIP LOCKED}로 짧게 한다
 * (기본 격리 수준의 갭 락을 피하고, 여러 스레드가 같은 대상을 가져가지 않게 한다, DB 1장).
 */
@Repository
class JdbcJobQueue implements JobQueue {

    private final JdbcClient jdbc;
    private final Ids ids;

    JdbcJobQueue(JdbcClient jdbc, Ids ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    @Override
    @Transactional
    public void enqueue(NewRequest request, List<NewTask> tasks, Instant now) {
        // 운영자의 수동 실행(ADMIN)은 작업자를 운영자 계정으로 남긴다(ADR 0039). 그 밖의 작업자는 회원이다.
        boolean byOperator = request.trigger() == TriggerSource.ADMIN && request.actorUserId() != null;
        jdbc.sql("""
                        INSERT INTO job_request (id, created_at, updated_at, version, job_type, trigger_source,
                            execution_mode, actor_type, actor_user_id, actor_operator_id, user_visible_owner_id, status,
                            priority,
                            frozen_parameters, reason, dry_run, source_request_id)
                        VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, 'QUEUED', ?, ?, ?, ?, NULL)
                        """)
                .params(bytes(request.id()), utc(now), utc(now), request.type().name(), request.trigger().name(),
                        request.mode().name(),
                        byOperator ? "OPERATOR" : request.actorUserId() == null ? "SYSTEM" : "USER",
                        byOperator ? null : bytes(request.actorUserId()),
                        byOperator ? bytes(request.actorUserId()) : null, bytes(request.ownerUserId()),
                        request.priority(),
                        request.frozenParametersJson(), request.reason(), request.dryRun())
                .update();
        for (NewTask task : tasks) {
            jdbc.sql("""
                            INSERT INTO job_task (id, created_at, updated_at, version, job_request_id, target_type,
                                target_id, target_key, status, fixed_parameters, claimed_by, claimed_until)
                            VALUES (?, ?, ?, 0, ?, ?, NULL, ?, 'QUEUED', ?, NULL, NULL)
                            """)
                    .params(bytes(task.id()), utc(now), utc(now), bytes(request.id()), task.targetType(),
                            task.targetKey(), task.fixedParametersJson())
                    .update();
        }
        if (tasks.isEmpty()) {
            // 대상이 없는 요청은 기다릴 것이 없다.
            jdbc.sql("UPDATE job_request SET status = 'SUCCEEDED' WHERE id = ?").param(bytes(request.id())).update();
        }
    }

    @Override
    @Transactional
    public Optional<ClaimedTask> claimNext(
            String workerId, Instant now, Duration lease, Set<ExecutionMode> modes, int maxAttempts) {
        List<String> modeNames = modes.stream().map(Enum::name).toList();
        // 1단계: 잠그지 않고 후보를 우선순위 순으로 고른다.
        // 2단계: 후보를 하나씩 기본키로 잠근다(SKIP LOCKED). 정렬이 들어간 잠금 조회는 훑은 행을 전부 잠가서,
        // 다른 워커가 가져갈 수 있는 대상까지 막기 때문이다.
        List<byte[]> candidates = jdbc.sql("""
                        SELECT t.id
                        FROM job_task t JOIN job_request r ON r.id = t.job_request_id
                        WHERE r.execution_mode IN (:modes) AND r.status IN ('QUEUED', 'RUNNING')
                          AND (t.status = 'QUEUED' OR (t.status = 'RUNNING' AND t.claimed_until < :now))
                        ORDER BY r.priority, t.created_at, t.id
                        LIMIT 20
                        """)
                .param("modes", modeNames)
                .param("now", utc(now))
                .query(byte[].class)
                .list();
        Optional<Map<String, Object>> row = Optional.empty();
        for (byte[] candidate : candidates) {
            row = jdbc.sql("""
                            SELECT t.id AS task_id, t.job_request_id, r.job_type, r.execution_mode, r.dry_run,
                                   CAST(t.fixed_parameters AS CHAR) AS fixed_parameters, t.status AS task_status,
                                   CAST(JSON_EXTRACT(r.frozen_parameters, '$.maxAttempts') AS SIGNED) AS max_attempts
                            FROM job_task t JOIN job_request r ON r.id = t.job_request_id
                            WHERE t.id = :id
                              AND (t.status = 'QUEUED' OR (t.status = 'RUNNING' AND t.claimed_until < :now))
                            FOR UPDATE OF t SKIP LOCKED
                            """)
                    .param("id", candidate)
                    .param("now", utc(now))
                    .query()
                    .listOfRows()
                    .stream()
                    .findFirst();
            if (row.isPresent()) {
                break;
            }
        }
        if (row.isEmpty()) {
            return Optional.empty();
        }
        byte[] taskId = (byte[]) row.get().get("task_id");
        byte[] requestId = (byte[]) row.get().get("job_request_id");
        if ("RUNNING".equals(row.get().get("task_status"))) {
            // 임대가 끝난 실행: 워커가 죽은 것으로 보고 그 시도를 닫는다.
            jdbc.sql("""
                            UPDATE job_task_attempt SET ended_at = ?, error_code = 'LEASE_EXPIRED'
                            WHERE task_id = ? AND ended_at IS NULL
                            """)
                    .params(utc(now), taskId)
                    .update();
        }
        int attemptNo = jdbc.sql("SELECT COALESCE(MAX(attempt_no), 0) + 1 FROM job_task_attempt WHERE task_id = ?")
                .param(taskId)
                .query(Integer.class)
                .single();
        // 시도 한도는 요청에 고정된 값(스케줄 설정의 사본, admin SPEC A6)을 쓰고, 운영자가 재시작한 뒤의 시도만 센다.
        Object frozenMax = row.get().get("max_attempts");
        int limit = frozenMax instanceof Number number && number.intValue() >= 1 ? number.intValue() : maxAttempts;
        int attemptsSinceRestart = jdbc.sql("""
                        SELECT COUNT(*) FROM job_task_attempt a
                        WHERE a.task_id = ? AND a.started_at >= COALESCE(
                            (SELECT MAX(o.created_at) FROM job_operation o
                             WHERE o.job_request_id = ? AND o.operation = 'RESTART'), '1970-01-01')
                        """)
                .params(taskId, requestId)
                .query(Integer.class)
                .single();
        if (attemptsSinceRestart + 1 > limit) {
            // 자동으로 더 돌리지 않는다. 운영자가 판단한다.
            jdbc.sql("""
                            UPDATE job_task SET status = 'RECOVERY_REQUIRED', claimed_by = NULL, claimed_until = NULL,
                                version = version + 1, updated_at = ? WHERE id = ?
                            """)
                    .params(utc(now), taskId)
                    .update();
            refreshRequestStatus(requestId, now);
            return Optional.empty();
        }
        jdbc.sql("""
                        UPDATE job_task SET status = 'RUNNING', claimed_by = ?, claimed_until = ?,
                            version = version + 1, updated_at = ? WHERE id = ?
                        """)
                .params(workerId, utc(now.plus(lease)), utc(now), taskId)
                .update();
        jdbc.sql("UPDATE job_request SET status = 'RUNNING', updated_at = ? WHERE id = ? AND status = 'QUEUED'")
                .params(utc(now), requestId)
                .update();
        jdbc.sql("""
                        INSERT INTO job_task_attempt (id, task_id, attempt_no, started_at)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(bytes(ids.next()), taskId, attemptNo, utc(now))
                .update();
        return Optional.of(new ClaimedTask(
                UuidV7.fromBytes(taskId),
                UuidV7.fromBytes(requestId),
                JobType.valueOf((String) row.get().get("job_type")),
                ExecutionMode.valueOf((String) row.get().get("execution_mode")),
                Boolean.TRUE.equals(row.get().get("dry_run")) || Integer.valueOf(1).equals(row.get().get("dry_run")),
                (String) row.get().get("fixed_parameters"),
                attemptNo));
    }

    @Override
    @Transactional
    public void enqueueCancelled(NewRequest request, String reasonCode, Instant now) {
        enqueue(new NewRequest(
                        request.id(), request.type(), request.trigger(), request.mode(), request.actorUserId(),
                        request.ownerUserId(), request.priority(), request.frozenParametersJson(), reasonCode,
                        request.dryRun()),
                List.of(), now);
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE id = ?").param(bytes(request.id())).update();
    }

    @Override
    @Transactional
    public void release(UUID taskId, String workerId, int attemptNo, Instant now) {
        int updated = jdbc.sql("""
                        UPDATE job_task SET status = 'QUEUED', claimed_by = NULL, claimed_until = NULL,
                            version = version + 1, updated_at = ?
                        WHERE id = ? AND claimed_by = ? AND status = 'RUNNING'
                        """)
                .params(utc(now), bytes(taskId), workerId)
                .update();
        if (updated == 1) {
            jdbc.sql("DELETE FROM job_task_attempt WHERE task_id = ? AND attempt_no = ? AND ended_at IS NULL")
                    .params(bytes(taskId), attemptNo)
                    .update();
        }
    }

    @Override
    public boolean hasUnfinishedTasks(UUID requestId) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM job_task
                        WHERE job_request_id = ? AND status IN ('QUEUED', 'RUNNING')
                        """)
                .param(bytes(requestId))
                .query(Integer.class)
                .single() > 0;
    }

    @Override
    public boolean heartbeat(UUID taskId, String workerId, Instant now, Duration lease) {
        return jdbc.sql("""
                        UPDATE job_task SET claimed_until = ?
                        WHERE id = ? AND claimed_by = ? AND status = 'RUNNING'
                        """)
                .params(utc(now.plus(lease)), bytes(taskId), workerId)
                .update() == 1;
    }

    @Override
    public void attachBatchExecution(UUID taskId, int attemptNo, long batchJobExecutionId) {
        jdbc.sql("UPDATE job_task_attempt SET batch_job_execution_id = ? WHERE task_id = ? AND attempt_no = ?")
                .params(batchJobExecutionId, bytes(taskId), attemptNo)
                .update();
    }

    @Override
    @Transactional
    public boolean complete(
            UUID taskId, String workerId, int attemptNo, JobStatus taskStatus, String countsJson, String errorCode,
            Instant now) {
        int updated = jdbc.sql("""
                        UPDATE job_task SET status = ?, claimed_by = NULL, claimed_until = NULL,
                            version = version + 1, updated_at = ?
                        WHERE id = ? AND claimed_by = ? AND status = 'RUNNING'
                        """)
                .params(taskStatus.name(), utc(now), bytes(taskId), workerId)
                .update();
        if (updated != 1) {
            // 임대를 잃었다. 이어받은 쪽의 결과가 기준이다.
            Telemetry.leaseLost();
            return false;
        }
        jdbc.sql("""
                        UPDATE job_task_attempt SET counts = ?, error_code = ?, ended_at = ?
                        WHERE task_id = ? AND attempt_no = ?
                        """)
                .params(countsJson, errorCode, utc(now), bytes(taskId), attemptNo)
                .update();
        byte[] requestId = jdbc.sql("SELECT job_request_id FROM job_task WHERE id = ?")
                .param(bytes(taskId))
                .query(byte[].class)
                .single();
        refreshRequestStatus(requestId, now);
        return true;
    }

    /** 대상들의 상태로 요청 상태를 정한다. 중지 요청 중이면 남은 대상이 끝날 때 STOPPED가 된다. */
    private void refreshRequestStatus(byte[] requestId, Instant now) {
        List<String> statuses = jdbc.sql("SELECT status FROM job_task WHERE job_request_id = ?")
                .param(requestId)
                .query(String.class)
                .list();
        boolean stopRequested = "STOP_REQUESTED".equals(jdbc.sql("SELECT status FROM job_request WHERE id = ?")
                .param(requestId).query(String.class).single());
        String status;
        if (statuses.stream().anyMatch(s -> s.equals("QUEUED") || s.equals("RUNNING"))) {
            status = stopRequested ? "STOP_REQUESTED" : "RUNNING";
        } else if (statuses.contains("STOPPED")) {
            // 중지된 대상이 있으면 STOPPED. 중지가 반영되기 전에 다 끝났으면 아래에서 실제 결과로 둔다.
            status = "STOPPED";
        } else if (statuses.contains("RECOVERY_REQUIRED")) {
            status = "RECOVERY_REQUIRED";
        } else if (statuses.stream().allMatch(s -> s.equals("SUCCEEDED"))) {
            status = "SUCCEEDED";
        } else if (statuses.stream().allMatch(s -> s.equals("FAILED"))) {
            status = "FAILED";
        } else {
            status = "PARTIAL_FAILED";
        }
        jdbc.sql("UPDATE job_request SET status = ?, version = version + 1, updated_at = ? WHERE id = ?")
                .params(status, utc(now), requestId)
                .update();
        if (!status.equals("RUNNING") && !status.equals("STOP_REQUESTED")) {
            Telemetry.jobRequestFinished(
                    jdbc.sql("SELECT job_type FROM job_request WHERE id = ?").param(requestId).query(String.class).single(),
                    status);
        }
    }

    private static final String REQUEST_SELECT = """
            SELECT r.id, r.job_type, r.status, r.trigger_source, r.dry_run, r.created_at, r.updated_at,
                   COALESCE(SUM(JSON_EXTRACT(a.counts, '$.target')), 0) AS target_count,
                   COALESCE(SUM(JSON_EXTRACT(a.counts, '$.success')), 0) AS success_count,
                   COALESCE(SUM(JSON_EXTRACT(a.counts, '$.failed')), 0) AS failed_count,
                   COALESCE(SUM(JSON_EXTRACT(a.counts, '$.skipped')), 0) AS skipped_count
            FROM job_request r
            LEFT JOIN job_task t ON t.job_request_id = r.id
            LEFT JOIN job_task_attempt a ON a.task_id = t.id
                AND a.attempt_no = (SELECT MAX(x.attempt_no) FROM job_task_attempt x WHERE x.task_id = t.id)
            """;

    private static final String REQUEST_GROUP =
            " GROUP BY r.id, r.job_type, r.status, r.trigger_source, r.dry_run, r.created_at, r.updated_at";

    @Override
    public Optional<RequestView> findRequest(UUID requestId, UUID ownerUserId) {
        List<Object> params = new ArrayList<>();
        params.add(bytes(requestId));
        String owner = "";
        if (ownerUserId != null) {
            owner = " AND r.user_visible_owner_id = ?";
            params.add(bytes(ownerUserId));
        }
        return jdbc.sql(REQUEST_SELECT + " WHERE r.id = ?" + owner + REQUEST_GROUP)
                .params(params)
                .query(JdbcJobQueue::request)
                .optional();
    }

    @Override
    public Optional<RequestView> latestRequest(
            UUID actorUserId, JobType type, TriggerSource trigger, String coveringJson, Instant since) {
        List<Object> params = new ArrayList<>();
        params.add(bytes(actorUserId));
        params.add(type.name());
        params.add(trigger.name());
        params.add(utc(since));
        String covering = "";
        if (coveringJson != null) {
            covering = " AND JSON_CONTAINS(r.frozen_parameters, CAST(? AS JSON))";
            params.add(coveringJson);
        }
        return jdbc.sql(REQUEST_SELECT
                        + " WHERE r.actor_user_id = ? AND r.job_type = ? AND r.trigger_source = ? AND r.created_at > ?"
                        + covering + REQUEST_GROUP + " ORDER BY r.created_at DESC, r.id DESC LIMIT 1")
                .params(params)
                .query(JdbcJobQueue::request)
                .optional();
    }

    private static RequestView request(ResultSet rs, int rowNum) throws SQLException {
        return new RequestView(
                UuidV7.fromBytes(rs.getBytes("id")),
                JobType.valueOf(rs.getString("job_type")),
                JobStatus.valueOf(rs.getString("status")),
                TriggerSource.valueOf(rs.getString("trigger_source")),
                rs.getBoolean("dry_run"),
                rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                rs.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                rs.getInt("target_count"),
                rs.getInt("success_count"),
                rs.getInt("failed_count"),
                rs.getInt("skipped_count"));
    }

    private static byte[] bytes(UUID id) {
        return id == null ? null : UuidV7.toBytes(id);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
