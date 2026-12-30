package com.kharmine.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.jobs.JobAdminService;
import com.kharmine.common.application.jobs.JobAdminService.ManualRun;
import com.kharmine.common.application.jobs.JobAdminService.RecalculationBasis;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter.Scenario;
import com.kharmine.common.testsupport.KharmineMySql;
import com.kharmine.worker.WorkerTestSupport.MutableClock;
import com.kharmine.worker.batch.BatchTaskLauncher;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 운영자 배치 동작이 worker에서 실제로 어떻게 처리되는지 (admin TEST 1장 배치 운영, M5 장애 테스트).
 * Admin 화면의 폼이 부르는 것과 같은 유스케이스({@link JobAdminService})로 요청하고, 실행기는 직접 불러 순서를 통제한다.
 */
@SpringBootTest(properties = "kharmine.worker.loops-enabled=false")
@Import(WorkerTestSupport.class)
class WorkerAdminOperationsIT {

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
    MarketDataAdapter adapter;

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    com.kharmine.common.application.operator.OperatorProvisioningService operatorProvisioning;

    @Autowired
    AssetAccountService accounts;

    @Autowired
    LedgerService ledger;

    @Autowired
    Ids ids;

    @Autowired
    MutableClock clock;

    MockMarketDataAdapter mock;
    UUID operator;

    @BeforeEach
    void setUp() {
        clock.resetToNow();
        mock = (MockMarketDataAdapter) adapter;
        mock.use(Scenario.NORMAL);
        mock.slowDelay(Duration.ofSeconds(3));
        mock.resetRecording();
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("""
                UPDATE job_request SET status = 'CANCELLED'
                WHERE status IN ('QUEUED', 'RUNNING', 'STOP_REQUESTED')
                """).update();
        jdbc.sql("UPDATE resource_lease SET owner_token = NULL, lease_until = NULL").update();
        jdbc.sql("DELETE FROM price_fetch_inflight").update();
        jdbc.sql("DELETE FROM price_current").update();
        jdbc.sql("DELETE FROM fx_current").update();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        // 운영 작업의 작업자는 운영자 계정이다(ADR 0039).
        operator = operatorProvisioning.ensureActiveOperator("op-" + suffix + "@example.com", "op" + suffix,
                "operator test passphrase").operatorId();
    }

    // --- 준비 도구 ---

    private void syncInstruments() {
        UUID requestId = ids.next();
        queue.enqueue(new NewRequest(requestId, JobType.INSTRUMENT_SYNC, TriggerSource.SYSTEM, ExecutionMode.SPRING_BATCH,
                        null, null, JobQueue.PRIORITY_BACKGROUND, "{}", null, false),
                List.of(new NewTask(ids.next(), "SYSTEM", "INSTRUMENT_SYNC", "{}")), clock.instant());
        assertThat(launcher.runNext()).isTrue();
    }

    private UUID instrument(String symbol) {
        return UuidV7.fromBytes(jdbc.sql("SELECT id FROM instrument WHERE symbol = ? AND valid_to IS NULL")
                .param(symbol).query(byte[].class).single());
    }

    private UUID holder() {
        syncInstruments();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UUID user = provisioning.ensureActiveUser("h-" + suffix + "@example.com", "h" + suffix,
                "holder test passphrase").userId();
        UUID account = accounts.create(user, "운영 테스트", null, null, false).id();
        for (String symbol : List.of("KHX", "KHY", "KHZ")) {
            ledger.record(user, new TransactionInput(account, new LedgerLine(EntryType.OPENING_POSITION,
                    LocalDate.parse("2026-12-01"), instrument(symbol), "KRW", new BigDecimal("10"), null, null, null,
                    null, false, null, null), null));
        }
        return user;
    }

    /** 종목 묶음 두 개짜리 시세 요청(묶음마다 task 하나). */
    private UUID twoBatchPriceSync() {
        UUID requestId = ids.next();
        queue.enqueue(new NewRequest(requestId, JobType.PRICE_SYNC, TriggerSource.ADMIN, ExecutionMode.SPRING_BATCH,
                        operator, null, JobQueue.PRIORITY_BACKGROUND, "{\"maxAttempts\":3}", "테스트", false),
                List.of(new NewTask(ids.next(), "INSTRUMENT_BATCH", "batch-0",
                                PriceTaskParameters.toJson("TEST", List.of(instrument("KHX")), Set.of())),
                        new NewTask(ids.next(), "INSTRUMENT_BATCH", "batch-1",
                                PriceTaskParameters.toJson("TEST", List.of(instrument("KHY"), instrument("KHZ")),
                                        Set.of()))),
                clock.instant());
        return requestId;
    }

    private JobStatus status(UUID requestId) {
        return queue.findRequest(requestId, null).orElseThrow().status();
    }

    private List<String> taskStatuses(UUID requestId) {
        return jdbc.sql("SELECT status FROM job_task WHERE job_request_id = ? ORDER BY target_key")
                .param(UuidV7.toBytes(requestId)).query(String.class).list();
    }

    private String keyWithStatus(UUID requestId, String status) {
        return jdbc.sql("SELECT target_key FROM job_task WHERE job_request_id = ? AND status = ?")
                .params(UuidV7.toBytes(requestId), status).query(String.class).single();
    }

    private List<Long> executions(UUID requestId, String targetKey) {
        return jdbc.sql("""
                        SELECT a.batch_job_execution_id FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id = ? AND t.target_key = ? ORDER BY a.attempt_no
                        """)
                .params(UuidV7.toBytes(requestId), targetKey).query(Long.class).list();
    }

    private int count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }

    // --- 테스트 ---

    @Test
    @DisplayName("AT-44 성공 task가 섞인 요청을 재시작하면 실패 task만 같은 JobInstance의 새 JobExecution으로 돈다")
    void at44_restartRunsOnlyFailedTasksAsNewExecutions() {
        holder();
        UUID requestId = twoBatchPriceSync();
        // 두 묶음의 실행 순서는 정하지 않는다. 먼저 돈 묶음은 정상, 나중 묶음은 키 만료로 실패시킨다.
        assertThat(launcher.runNext()).isTrue();
        String okKey = keyWithStatus(requestId, "SUCCEEDED");
        String failKey = okKey.equals("batch-0") ? "batch-1" : "batch-0";
        mock.use(Scenario.AUTH_EXPIRED);                        // 운영자 키 만료
        assertThat(launcher.runNext()).isTrue();               // 재시도 없이 실패
        assertThat(taskStatuses(requestId)).containsExactlyInAnyOrder("SUCCEEDED", "FAILED");
        assertThat(keyWithStatus(requestId, "FAILED")).isEqualTo(failKey);
        assertThat(status(requestId)).isEqualTo(JobStatus.PARTIAL_FAILED);
        // 업무상 실패한 대상의 Batch 실행은 COMPLETED가 아니다(그래야 같은 taskId로 재시작할 수 있다).
        assertThat(jdbc.sql("SELECT STATUS FROM BATCH_JOB_EXECUTION WHERE JOB_EXECUTION_ID = ?")
                .param(executions(requestId, failKey).get(0)).query(String.class).single()).isEqualTo("FAILED");

        // 키를 교체한 뒤(서버 설정) 운영자가 재시작한다.
        mock.use(Scenario.NORMAL);
        jobAdmin.restart(operator, requestId, "키 교체 후 재시작", null);
        assertThat(status(requestId)).isEqualTo(JobStatus.QUEUED);
        assertThat(taskStatuses(requestId)).containsExactlyInAnyOrder("SUCCEEDED", "QUEUED");
        assertThat(launcher.runNext()).isTrue();
        assertThat(launcher.runNext()).isFalse();

        assertThat(status(requestId)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(executions(requestId, okKey)).hasSize(1);  // 성공 대상은 다시 돌지 않았다.
        List<Long> failedTask = executions(requestId, failKey);
        assertThat(failedTask).hasSize(2).doesNotHaveDuplicates();
        assertThat(count("""
                        SELECT COUNT(DISTINCT JOB_INSTANCE_ID) FROM BATCH_JOB_EXECUTION
                        WHERE JOB_EXECUTION_ID IN (?, ?)
                        """, failedTask.get(0), failedTask.get(1))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM job_operation WHERE job_request_id = ? AND operation = 'RESTART'",
                (Object) UuidV7.toBytes(requestId))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE action = 'JOB_RESTART' AND target_id = ?",
                requestId.toString())).isEqualTo(1);

        // 성공한 요청은 재시작할 수 없다.
        assertThatThrownBy(() -> jobAdmin.restart(operator, requestId, "다시", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_JOB_STATE));
    }

    @Test
    @DisplayName("실행 중 중지: 다음 확인 지점에서 멈추고 결과를 반영하지 않으며, 재시작하면 이어서 돈다")
    void stopIsCooperativeAndRestartable() throws Exception {
        holder();
        mock.use(Scenario.SLOW_RESPONSE);
        mock.slowDelay(Duration.ofMillis(1500));
        UUID requestId = twoBatchPriceSync();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> running = pool.submit(launcher::runNext);
            // batch-0이 실행 중이 될 때까지 기다린다.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (count("SELECT COUNT(*) FROM job_task WHERE job_request_id = ? AND status = 'RUNNING'",
                    (Object) UuidV7.toBytes(requestId)) == 0) {
                assertThat(System.nanoTime()).isLessThan(deadline);
                Thread.sleep(50);
            }
            jobAdmin.stop(operator, requestId, "제공자 지연", null);
            assertThat(status(requestId)).isEqualTo(JobStatus.STOP_REQUESTED);
            // 아직 시작하지 않은 묶음은 바로 STOPPED.
            assertThat(taskStatuses(requestId)).containsExactlyInAnyOrder("RUNNING", "STOPPED");
            assertThat(launcher.applyStopRequests()).isEqualTo(1);
            assertThat(running.get(15, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }
        assertThat(taskStatuses(requestId)).containsExactly("STOPPED", "STOPPED");
        assertThat(status(requestId)).isEqualTo(JobStatus.STOPPED);
        // 멈춘 묶음의 가격은 반영되지 않았다(받은 뒤 반영 직전에 멈춤). 0원도 쓰지 않는다.
        assertThat(count("SELECT COUNT(*) FROM price_current WHERE price_snapshot_id IS NOT NULL")).isZero();
        assertThat(launcher.runNext()).isFalse();

        mock.use(Scenario.NORMAL);
        jobAdmin.restart(operator, requestId, "지연 해소", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(requestId)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(count("SELECT COUNT(*) FROM price_current WHERE price_snapshot_id IS NOT NULL")).isEqualTo(3);
    }

    @Test
    @DisplayName("중복 실행 방지: 같은 요청을 동시에 두 번 재시작하면 한 번만 접수되고, 시작 전 취소는 실행되지 않는다")
    void concurrentRestartIsAcceptedOnceAndCancelPreventsExecution() throws Exception {
        holder();
        UUID requestId = twoBatchPriceSync();
        jobAdmin.stop(operator, requestId, "잠시 멈춤", null);
        assertThat(status(requestId)).isEqualTo(JobStatus.STOPPED);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Boolean> a = pool.submit(() -> restartAfter(start, requestId));
            Future<Boolean> b = pool.submit(() -> restartAfter(start, requestId));
            start.countDown();
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("SELECT COUNT(*) FROM job_operation WHERE job_request_id = ? AND operation = 'RESTART'",
                (Object) UuidV7.toBytes(requestId))).isEqualTo(1);

        // 시작 전이면 취소할 수 있고, 취소한 요청은 실행되지 않는다.
        jobAdmin.cancel(operator, requestId, "필요 없어짐", null);
        assertThat(status(requestId)).isEqualTo(JobStatus.CANCELLED);
        assertThat(launcher.runNext()).isFalse();
        assertThatThrownBy(() -> jobAdmin.cancel(operator, requestId, "다시", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_JOB_STATE));
    }

    private boolean restartAfter(CountDownLatch start, UUID requestId) throws InterruptedException {
        start.await();
        try {
            jobAdmin.restart(operator, requestId, "동시 재시작", null);
            return true;
        } catch (DomainException e) {
            assertThat(e.code()).isEqualTo(ErrorCode.INVALID_JOB_STATE);
            return false;
        }
    }

    @Test
    @DisplayName("제공자가 모르는 종목은 매핑 문제로 격리되고(자동 연결 없음), 검증 전용 실행은 격리하지 않는다")
    void unknownInstrumentIsQuarantinedForManualMapping() {
        holder();
        UUID khz = instrument("KHZ");
        jdbc.sql("DELETE FROM instrument_mapping_issue WHERE instrument_id = ?").param(UuidV7.toBytes(khz)).update();
        mock.use(Scenario.UNKNOWN_INSTRUMENT);

        jobAdmin.requestManual(operator, new ManualRun(JobType.PRICE_SYNC, true, List.of(), null, null, true), "검증", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM instrument_mapping_issue WHERE instrument_id = ?",
                (Object) UuidV7.toBytes(khz))).isZero();

        UUID real = jobAdmin.requestManual(operator,
                new ManualRun(JobType.PRICE_SYNC, true, List.of(), null, null, false), "실제", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(real)).isEqualTo(JobStatus.PARTIAL_FAILED);
        assertThat(count("""
                        SELECT COUNT(*) FROM instrument_mapping_issue
                        WHERE instrument_id = ? AND status = 'OPEN' AND issue_type = 'UNMAPPED_INSTRUMENT'
                        """, (Object) UuidV7.toBytes(khz))).isEqualTo(1);
        // 다음 실행에서 다시 모른다고 해도 열린 문제는 하나뿐이다.
        UUID again = jobAdmin.requestManual(operator,
                new ManualRun(JobType.PRICE_SYNC, true, List.of(), null, null, false), "다시", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(again)).isEqualTo(JobStatus.PARTIAL_FAILED);
        assertThat(count("SELECT COUNT(*) FROM instrument_mapping_issue WHERE instrument_id = ? AND status = 'OPEN'",
                (Object) UuidV7.toBytes(khz))).isEqualTo(1);
    }

    @Test
    @DisplayName("AT-36 Admin 수동 실행의 검증 전용은 가격을 바꾸지 않고, 라벨 재생성·재계산도 Spring Batch로 돈다")
    void manualRunsFromAdmin() {
        UUID user = holder();
        UUID dry = jobAdmin.requestManual(operator,
                new ManualRun(JobType.PRICE_SYNC, true, List.of(), null, null, true), "검증", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(dry)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(count("SELECT COUNT(*) FROM price_current")).isZero();
        assertThat(count("SELECT COUNT(*) FROM job_request WHERE id = ? AND dry_run = TRUE AND trigger_source = 'ADMIN'",
                (Object) UuidV7.toBytes(dry))).isEqualTo(1);

        // 같은 유형이 대기 중이면 새 수동 실행을 받지 않는다.
        UUID real = jobAdmin.requestManual(operator,
                new ManualRun(JobType.PRICE_SYNC, true, List.of(), null, null, false), "실제", null);
        assertThatThrownBy(() -> jobAdmin.requestManual(operator,
                new ManualRun(JobType.PRICE_SYNC, true, List.of(), null, null, false), "또", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.JOB_ALREADY_RUNNING));
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(real)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(count("SELECT COUNT(*) FROM price_current WHERE price_snapshot_id IS NOT NULL")).isEqualTo(3);

        UUID badge = jobAdmin.requestManual(operator,
                new ManualRun(JobType.BADGE_REBUILD, false, List.of(user), null, null, false), "라벨 점검", null);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(badge)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(count("""
                        SELECT COUNT(*) FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id = ? AND a.batch_job_execution_id IS NOT NULL
                        """, (Object) UuidV7.toBytes(badge))).isEqualTo(1);

        // 없는 대상·대상 없음은 접수하지 않는다.
        assertThatThrownBy(() -> jobAdmin.requestManual(operator, new ManualRun(JobType.PORTFOLIO_RECALCULATE, false,
                List.of(UUID.randomUUID()), RecalculationBasis.CURRENT, null, false), "x", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST));
        assertThatThrownBy(() -> jobAdmin.requestManual(operator,
                new ManualRun(JobType.BADGE_REBUILD, false, List.of(), null, null, false), "x", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST));
    }
}
