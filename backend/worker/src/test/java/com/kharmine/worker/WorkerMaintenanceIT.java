package com.kharmine.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.WithdrawalService;
import com.kharmine.common.application.jobs.JobAdminService;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.jobs.SchedulePlanner;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.integrations.metrics.MetricsServer;
import com.kharmine.common.testsupport.KharmineMySql;
import com.kharmine.worker.WorkerTestSupport.MutableClock;
import com.kharmine.worker.batch.BatchTaskLauncher;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 탈퇴 처리(ACCOUNT_DELETION)와 야간 정리(HOUSEKEEPING)가 큐 → Spring Batch로 실제로 도는지 (AT-60, ARCH 12장). */
@SpringBootTest(properties = {"kharmine.worker.loops-enabled=false", "METRICS_PORT=0"})
@Import(WorkerTestSupport.class)
class WorkerMaintenanceIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JobQueue queue;

    @Autowired
    JobAdminService jobAdmin;

    @Autowired
    BatchTaskLauncher launcher;

    @Autowired
    SchedulePlanner planner;

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    com.kharmine.common.application.operator.OperatorProvisioningService operatorProvisioning;

    @Autowired
    AssetAccountService accounts;

    @Autowired
    LedgerService ledger;

    @Autowired
    WithdrawalService withdrawals;

    @Autowired
    Ids ids;

    @Autowired
    MutableClock clock;

    @Autowired
    MetricsServer metrics;

    UUID operator;

    @BeforeEach
    void setUp() {
        clock.resetToNow();
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("""
                UPDATE job_request SET status = 'CANCELLED'
                WHERE status IN ('QUEUED', 'RUNNING', 'STOP_REQUESTED')
                """).update();
        operator = user(true);
    }

    // --- 도우미 ---

    private UUID user(boolean isOperator) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        // 운영자는 운영자 계정, 그 밖은 서비스 회원 계정이다(ADR 0039).
        return isOperator
                ? operatorProvisioning.ensureActiveOperator("m-" + suffix + "@example.com", "m" + suffix,
                        "maintenance test passphrase").operatorId()
                : provisioning.ensureActiveUser("m-" + suffix + "@example.com", "m" + suffix,
                        "maintenance test passphrase").userId();
    }

    private UUID accountWithCash(UUID owner, String amount) {
        UUID account = accounts.create(owner, "정리 테스트", null, null, false).id();
        ledger.record(owner, new TransactionInput(account, new LedgerLine(EntryType.CASH_IN,
                LocalDate.parse("2026-12-01"), null, "KRW", null, null, null, null, new BigDecimal(amount), true,
                null, null), null));
        return account;
    }

    private UUID enqueue(JobType type, ExecutionMode mode) {
        UUID requestId = ids.next();
        queue.enqueue(new NewRequest(requestId, type, TriggerSource.SYSTEM, mode, null, null,
                        JobQueue.PRIORITY_BACKGROUND, "{}", null, false),
                List.of(new NewTask(ids.next(), "SYSTEM", type.name(), "{}")), clock.instant());
        return requestId;
    }

    private JobStatus status(UUID requestId) {
        return queue.findRequest(requestId, null).orElseThrow().status();
    }

    private int count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }

    private void age(UUID requestId, Duration age) {
        jdbc.sql("UPDATE job_request SET updated_at = ? WHERE id = ?")
                .params(utc(clock.instant().minus(age)), UuidV7.toBytes(requestId)).update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private long executionOf(UUID requestId) {
        return jdbc.sql("""
                        SELECT MAX(a.batch_job_execution_id) FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id = ?
                        """).param(UuidV7.toBytes(requestId)).query(Long.class).single();
    }

    private UUID runHousekeeping() {
        UUID requestId = enqueue(JobType.HOUSEKEEPING, ExecutionMode.SPRING_BATCH);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(requestId)).isEqualTo(JobStatus.SUCCEEDED);
        return requestId;
    }

    // --- 테스트 ---

    @Test
    @DisplayName("AT-60 탈퇴 작업: 실패하면 아무것도 지우지 않고 FAILED로 남고, 재시작하면 WITHDRAWN이 된다")
    void at60_deletionJobIsAtomicAndRestartable() {
        UUID user = user(false);
        accountWithCash(user, "1000000");
        UUID job = withdrawals.request(user, "test-" + UUID.randomUUID(), null).jobRequestId();
        // 삭제 도중 DB 오류: 지울 수 없는 행을 하나 만든다(외부 테이블의 FK).
        jdbc.sql("CREATE TABLE it_block_delete (account_id BINARY(16) NOT NULL, "
                + "FOREIGN KEY (account_id) REFERENCES asset_account (id))").update();
        try {
            jdbc.sql("INSERT INTO it_block_delete SELECT id FROM asset_account WHERE owner_user_id = ?")
                    .param(UuidV7.toBytes(user)).update();
            assertThat(launcher.runNext()).isTrue();
        } finally {
            jdbc.sql("DROP TABLE it_block_delete").update();
        }
        assertThat(status(job)).isEqualTo(JobStatus.FAILED);
        assertThat(jdbc.sql("SELECT CONCAT(status, ':', sanitized_error) FROM account_deletion_request WHERE user_id = ?")
                .param(UuidV7.toBytes(user)).query(String.class).single()).isEqualTo("FAILED:INTERNAL_ERROR");
        assertThat(count("SELECT COUNT(*) FROM ledger_entry WHERE owner_user_id = ?", (Object) UuidV7.toBytes(user)))
                .as("반만 지워지지 않는다").isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM app_user WHERE id = ? AND account_status = 'WITHDRAWAL_PENDING' "
                + "AND email IS NOT NULL", (Object) UuidV7.toBytes(user))).isEqualTo(1);

        jobAdmin.restart(operator, job, "원인 제거 후 재시작", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(job)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(count("SELECT COUNT(*) FROM app_user WHERE id = ? AND account_status = 'WITHDRAWN' "
                + "AND email IS NULL", (Object) UuidV7.toBytes(user))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM asset_account WHERE owner_user_id = ?", (Object) UuidV7.toBytes(user)))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM account_deletion_request WHERE user_id = ? AND status = 'COMPLETED' "
                + "AND processed_at IS NOT NULL AND sanitized_error IS NULL", (Object) UuidV7.toBytes(user))).isEqualTo(1);
    }

    @Test
    @DisplayName("worker 지표: 작업·시세·큐 상태가 관리 포트에서 나온다")
    void exposesOperationalMetrics() throws Exception {
        runHousekeeping();
        String body = java.net.http.HttpClient.newHttpClient().send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                        "http://127.0.0.1:" + metrics.port() + MetricsServer.PATH)).build(),
                java.net.http.HttpResponse.BodyHandlers.ofString()).body();
        assertThat(body).contains(
                "job_request_total{jobType=\"HOUSEKEEPING\",status=\"SUCCEEDED\"}", "job_task_duration_seconds_count",
                "price_lag_seconds", "instruments_stale", "price_missing", "queue_oldest_age_seconds",
                "report_object_pending");
    }

    @Test
    @DisplayName("DAILY_HOUSEKEEPING은 04:30 KST에 하루 한 번 등록된다")
    void housekeepingIsScheduledDaily() {
        // 다음 04:30 KST(19:30 UTC) 직후로 시계를 옮긴다.
        Instant today = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).toLocalDate()
                .atTime(19, 30, 5).toInstant(ZoneOffset.UTC);
        Instant next = today.isAfter(clock.instant()) ? today : today.plus(Duration.ofDays(1));
        // 같은 DB를 쓰는 다른 테스트가 활성화 시각을 바꿔 두었을 수 있어 둘 다 맞춘다.
        jdbc.sql("UPDATE job_schedule SET activated_at = ?, last_planned_at = ? WHERE name = 'DAILY_HOUSEKEEPING'")
                .params(utc(next.minusSeconds(60)), utc(next.minusSeconds(60))).update();
        clock.set(next);
        planner.planDue();
        planner.planDue();
        assertThat(count("""
                SELECT COUNT(*) FROM job_schedule_firing f JOIN job_schedule s ON s.id = f.schedule_id
                JOIN job_request r ON r.id = f.job_request_id
                WHERE s.name = 'DAILY_HOUSEKEEPING' AND r.job_type = 'HOUSEKEEPING' AND f.scheduled_for = ?
                """, utc(next.minusSeconds(5)))).isEqualTo(1);
    }

    @Test
    @DisplayName("INV-09 어긋난 보유 캐시를 원장으로 고친다")
    void repairsHoldingsThatDifferFromTheLedger() {
        UUID owner = user(false);
        UUID account = accountWithCash(owner, "1000000");
        jdbc.sql("""
                        UPDATE holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id SET h.quantity = 999
                        WHERE s.account_id = ?
                        """).param(UuidV7.toBytes(account)).update();
        UUID requestId = runHousekeeping();
        assertThat(jdbc.sql("SELECT h.quantity FROM holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id "
                        + "WHERE s.account_id = ?").param(UuidV7.toBytes(account)).query(BigDecimal.class).single())
                .isEqualByComparingTo("1000000");
        // 단계별 건수가 실행 기록에 남는다.
        assertThat(jdbc.sql("SELECT STEP_NAME FROM BATCH_STEP_EXECUTION WHERE JOB_EXECUTION_ID = ? "
                        + "ORDER BY STEP_EXECUTION_ID").param(executionOf(requestId)).query(String.class).list())
                .containsExactly("verifyHoldings", "purgeFinishedJobs", "deleteExpiredRecords", "deleteStaleSessions");
        assertThat(jdbc.sql("SELECT WRITE_COUNT FROM BATCH_STEP_EXECUTION WHERE JOB_EXECUTION_ID = ? "
                        + "AND STEP_NAME = 'verifyHoldings'").param(executionOf(requestId)).query(Integer.class).single())
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("끝난 작업 정리: 7일·180일이 지난 것만, 메타데이터까지. 미완료·RECOVERY_REQUIRED·미완료 탈퇴는 남긴다")
    void purgesOnlyFinishedJobsPastRetention() {
        UUID oldBatch = runHousekeeping();
        long oldExecution = executionOf(oldBatch);
        UUID recentBatch = runHousekeeping();
        UUID recovery = runHousekeeping();
        jdbc.sql("UPDATE job_request SET status = 'RECOVERY_REQUIRED' WHERE id = ?").param(UuidV7.toBytes(recovery)).update();
        UUID oldLight = enqueue(JobType.BADGE_REBUILD, ExecutionMode.LIGHTWEIGHT);
        UUID recentLight = enqueue(JobType.BADGE_REBUILD, ExecutionMode.LIGHTWEIGHT);
        jdbc.sql("UPDATE job_task SET status = 'SUCCEEDED' WHERE job_request_id IN (?, ?)")
                .params(UuidV7.toBytes(oldLight), UuidV7.toBytes(recentLight)).update();
        jdbc.sql("UPDATE job_request SET status = 'SUCCEEDED' WHERE id IN (?, ?)")
                .params(UuidV7.toBytes(oldLight), UuidV7.toBytes(recentLight)).update();
        UUID pendingUser = user(false);
        UUID failedDeletion = withdrawals.request(pendingUser, "test-" + UUID.randomUUID(), null).jobRequestId();
        jdbc.sql("UPDATE job_task SET status = 'FAILED' WHERE job_request_id = ?")
                .param(UuidV7.toBytes(failedDeletion)).update();
        jdbc.sql("UPDATE job_request SET status = 'FAILED' WHERE id = ?").param(UuidV7.toBytes(failedDeletion)).update();

        age(oldBatch, Duration.ofDays(181));
        age(recentBatch, Duration.ofDays(179));
        age(recovery, Duration.ofDays(400));
        age(failedDeletion, Duration.ofDays(400));
        age(oldLight, Duration.ofDays(8));
        age(recentLight, Duration.ofDays(6));
        runHousekeeping();

        assertThat(queue.findRequest(oldBatch, null)).isEmpty();
        assertThat(queue.findRequest(oldLight, null)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM BATCH_JOB_EXECUTION WHERE JOB_EXECUTION_ID = ?", oldExecution)).isZero();
        assertThat(count("SELECT COUNT(*) FROM BATCH_STEP_EXECUTION WHERE JOB_EXECUTION_ID = ?", oldExecution)).isZero();
        for (UUID kept : List.of(recentBatch, recovery, recentLight, failedDeletion)) {
            assertThat(queue.findRequest(kept, null)).isPresent();
        }
        assertThat(count("SELECT COUNT(*) FROM BATCH_JOB_EXECUTION WHERE JOB_EXECUTION_ID IN (?, ?)",
                executionOf(recentBatch), executionOf(recovery))).isEqualTo(2);
    }

    @Test
    @DisplayName("만료된 멱등키·토큰과 끊긴 세션 활동을 지우고, 살아 있는 것은 남긴다")
    void deletesExpiredRecordsAndStaleSessions() {
        UUID owner = user(false);
        byte[] user = UuidV7.toBytes(owner);
        Instant now = clock.instant();
        String scope = "user:" + owner;
        for (String key : List.of("expired-key", "live-key-1")) {
            jdbc.sql("INSERT INTO idempotency_record (actor_scope, method, route, idempotency_key, request_hash, expires_at) "
                            + "VALUES (?, 'POST', '/x', ?, 'h', ?)")
                    .params(scope, key, utc(now.plusSeconds(key.startsWith("live") ? 3600 : -1))).update();
            jdbc.sql("INSERT INTO verification_token (id, user_id, purpose, token_hash, expires_at, created_at) "
                            + "VALUES (?, ?, 'PASSWORD_RESET', ?, ?, ?)")
                    .params(UuidV7.toBytes(ids.next()), user, key + owner,
                            utc(now.plusSeconds(key.startsWith("live") ? 3600 : -1)), utc(now)).update();
        }
        // 세션: 살아 있음 / 세션 행 없음 / 방금 로그인해 아직 저장 전 / 절대 만료.
        session("live-" + owner, user, now.minusSeconds(7200), now.plusSeconds(3600), true);
        session("gone-" + owner, user, now.minusSeconds(7200), now.plusSeconds(3600), false);
        session("new-" + owner, user, now.minusSeconds(5), now.plusSeconds(3600), false);
        session("over-" + owner, user, now.minusSeconds(50_000), now.minusSeconds(10), true);
        runHousekeeping();

        assertThat(jdbc.sql("SELECT idempotency_key FROM idempotency_record WHERE actor_scope = ?").param(scope)
                .query(String.class).list()).containsExactly("live-key-1");
        assertThat(count("SELECT COUNT(*) FROM verification_token WHERE user_id = ?", (Object) user)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT SUBSTRING_INDEX(framework_session_ref, '-', 1) FROM user_session_activity "
                        + "WHERE user_id = ?").param(user).query(String.class).list())
                .containsExactlyInAnyOrder("live", "new");
        jdbc.sql("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?").param(owner.toString()).update();
    }

    private void session(String ref, byte[] user, Instant authenticatedAt, Instant absoluteExpiry, boolean stored) {
        String id = UUID.nameUUIDFromBytes(ref.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        String sessionId = ref.substring(0, Math.min(ref.length(), 36));
        if (stored) {
            jdbc.sql("INSERT INTO SPRING_SESSION (PRIMARY_ID, SESSION_ID, CREATION_TIME, LAST_ACCESS_TIME, "
                            + "MAX_INACTIVE_INTERVAL, EXPIRY_TIME, PRINCIPAL_NAME) VALUES (?, ?, 1, 1, 1800, ?, ?)")
                    .params(id, sessionId, clock.instant().plusSeconds(1800).toEpochMilli(),
                            UuidV7.fromBytes(user).toString()).update();
        }
        jdbc.sql("INSERT INTO user_session_activity (management_id, framework_session_ref, user_id, authenticated_at, "
                        + "last_seen_at, absolute_expires_at, masked_ip, user_agent_summary) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'x', 'x')")
                .params(UuidV7.toBytes(ids.next()), sessionId, user, utc(authenticatedAt), utc(authenticatedAt),
                        utc(absoluteExpiry)).update();
    }
}
