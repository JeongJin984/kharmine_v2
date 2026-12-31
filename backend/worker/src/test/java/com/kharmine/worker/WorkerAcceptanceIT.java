package com.kharmine.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.jobs.LeaseStore;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.jobs.SchedulePlanner;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.common.application.support.Ids;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * M2 배치 인수 테스트: AT-36, 38, 41, 42, 43 (TEST 4장). 실제 MySQL과 Spring Batch JDBC 저장소로 돈다.
 * 백그라운드 루프는 끄고 실행기를 직접 불러 순서를 통제한다. 시세는 모의(MOCK) fixture다.
 */
@SpringBootTest(properties = "kharmine.worker.loops-enabled=false")
@Import(WorkerTestSupport.class)
class WorkerAcceptanceIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JobQueue queue;

    @Autowired
    LeaseStore leases;

    @Autowired
    MarketDataStore marketData;

    @Autowired
    MarketDataAdapter adapter;

    @Autowired
    BatchTaskLauncher launcher;

    @Autowired
    SchedulePlanner planner;

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    AssetAccountService accounts;

    @Autowired
    LedgerService ledger;

    @Autowired
    Ids ids;

    @Autowired
    MutableClock clock;

    MockMarketDataAdapter mock;

    @BeforeEach
    void setUp() {
        clock.resetToNow();
        mock = (MockMarketDataAdapter) adapter;
        mock.use(Scenario.NORMAL);
        mock.resetRecording();
        // 다른 테스트가 남긴 대기 작업·가격·잠금이 섞이지 않게 한다.
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("UPDATE resource_lease SET owner_token = NULL, lease_until = NULL").update();
        jdbc.sql("DELETE FROM price_fetch_inflight").update();
        jdbc.sql("DELETE FROM price_current").update();
        jdbc.sql("DELETE FROM fx_current").update();
    }

    // --- 준비 도구 ---

    private UUID enqueue(JobType type, boolean dryRun, List<NewTask> tasks) {
        UUID requestId = ids.next();
        queue.enqueue(
                new NewRequest(requestId, type, TriggerSource.SYSTEM, ExecutionMode.SPRING_BATCH, null, null,
                        JobQueue.PRIORITY_BACKGROUND, "{}", null, dryRun),
                tasks, clock.instant());
        return requestId;
    }

    private void syncInstruments() {
        enqueue(JobType.INSTRUMENT_SYNC, false, List.of(new NewTask(ids.next(), "SYSTEM", "INSTRUMENT_SYNC", "{}")));
        assertThat(launcher.runNext()).isTrue();
    }

    private UUID instrument(String symbol) {
        return UuidV7.fromBytes(jdbc.sql("SELECT id FROM instrument WHERE symbol = ? AND valid_to IS NULL")
                .param(symbol)
                .query(byte[].class)
                .single());
    }

    /** 사용자 한 명이 X 90주, Y 50주, Z 20주를 보유하게 한다(현금 반영 없음). */
    private void holdFixturePositions() {
        syncInstruments();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UUID user = provisioning
                .ensureActiveUser("worker-" + suffix + "@example.com", "w" + suffix, "worker test passphrase")
                .userId();
        UUID account = accounts.create(user, "배치 테스트", null, null, false).id();
        for (String[] position : new String[][] {{"KHX", "90"}, {"KHY", "50"}, {"KHZ", "20"}}) {
            ledger.record(user, new TransactionInput(
                    account,
                    new LedgerLine(EntryType.OPENING_POSITION, LocalDate.parse("2026-12-01"), instrument(position[0]),
                            "KRW", new BigDecimal(position[1]), null, null, null, null, false, null, null),
                    null));
        }
    }

    private UUID enqueuePriceSync(boolean dryRun) {
        List<UUID> instruments = new ArrayList<>(new TreeSet<>(marketData.allHeldInstrumentIds()));
        assertThat(instruments).hasSizeGreaterThanOrEqualTo(3);
        return enqueue(JobType.PRICE_SYNC, dryRun, List.of(new NewTask(
                ids.next(), "INSTRUMENT_BATCH", "batch-0",
                PriceTaskParameters.toJson("TEST", instruments, marketData.allHeldForeignCurrencies()))));
    }

    private JobStatus status(UUID requestId) {
        return queue.findRequest(requestId, null).orElseThrow().status();
    }

    private int count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }

    // --- 테스트 ---

    @Test
    void instrumentSyncFillsTheCatalogOnceAndIsRecordedInBatchTables() {
        syncInstruments();
        int afterFirst = count("SELECT COUNT(*) FROM instrument WHERE symbol IN ('KHX', 'KHY', 'KHZ', 'KHUS')");
        assertThat(afterFirst).isEqualTo(4);
        assertThat(count("""
                SELECT COUNT(*) FROM provider_instrument_map m JOIN market_data_provider p ON p.id = m.provider_id
                WHERE p.code = 'MOCK' AND m.provider_instrument_id LIKE 'MOCK:%' AND m.valid_to IS NULL
                """)).isEqualTo(4);
        assertThat(jdbc.sql("SELECT CONCAT(currency, ':', fractional_allowed) FROM instrument WHERE symbol = 'KHUS'")
                        .query(String.class)
                        .single())
                .isEqualTo("USD:1");

        // 다시 돌려도 종목이 늘지 않는다(새 대상이므로 새 JobInstance).
        UUID second = enqueue(JobType.INSTRUMENT_SYNC, false,
                List.of(new NewTask(ids.next(), "SYSTEM", "INSTRUMENT_SYNC", "{}")));
        assertThat(launcher.runNext()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM instrument WHERE symbol IN ('KHX', 'KHY', 'KHZ', 'KHUS')")).isEqualTo(4);
        assertThat(status(second)).isEqualTo(JobStatus.SUCCEEDED);

        // 시도 기록이 Spring Batch 실행을 가리키고, identifying 파라미터는 taskId뿐이다.
        Long executionId = jdbc.sql("""
                        SELECT a.batch_job_execution_id FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id
                        WHERE t.job_request_id = ?
                        """)
                .param(UuidV7.toBytes(second))
                .query(Long.class)
                .single();
        assertThat(executionId).isNotNull();
        assertThat(jdbc.sql("SELECT STATUS FROM BATCH_JOB_EXECUTION WHERE JOB_EXECUTION_ID = ?")
                        .param(executionId)
                        .query(String.class)
                        .single())
                .isEqualTo("COMPLETED");
        assertThat(jdbc.sql("""
                                SELECT PARAMETER_NAME FROM BATCH_JOB_EXECUTION_PARAMS
                                WHERE JOB_EXECUTION_ID = ? AND IDENTIFYING = 'Y'
                                """)
                        .param(executionId)
                        .query(String.class)
                        .list())
                .containsExactly("taskId");
    }

    @Test
    void priceSyncStoresPricesForEveryHeldInstrumentIgnoringTheCache() {
        holdFixturePositions();
        UUID first = enqueuePriceSync(false);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(first)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(marketData.priceQuotes(Set.of(instrument("KHX"))).get(instrument("KHX")).value())
                .isEqualByComparingTo("50000");
        int calls = mock.priceCalls().size();

        // 60초 캐시 안이어도 매일 전체 갱신은 다시 받는다(하루 기록용).
        clock.advance(Duration.ofSeconds(5));
        UUID second = enqueuePriceSync(false);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(second)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(mock.priceCalls().size()).isGreaterThan(calls);
        // 끝나면 업무 잠금을 놓는다.
        assertThat(leases.isHeldBy(LeaseStore.PRICE_SYNC, second.toString(), clock.instant())).isFalse();
        assertThat(launcher.runNext()).isFalse();
    }

    @Test
    @DisplayName("AT-36 dry-run은 가격·포인터를 바꾸지 않는다")
    void at36_dryRunChangesNothing() {
        holdFixturePositions();
        UUID real = enqueuePriceSync(false);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(real)).isEqualTo(JobStatus.SUCCEEDED);
        int snapshots = count("SELECT COUNT(*) FROM price_snapshot");
        String pointers = jdbc.sql("""
                        SELECT GROUP_CONCAT(CONCAT(HEX(instrument_id), ':', HEX(price_snapshot_id), ':', generation, ':',
                            last_fetched_at) ORDER BY instrument_id)
                        FROM price_current
                        """)
                .query(String.class)
                .single();
        int requests = count("SELECT COUNT(*) FROM job_request");

        clock.advance(Duration.ofMinutes(10));
        UUID dryRun = enqueuePriceSync(true);
        int callsBefore = mock.priceCalls().size();
        assertThat(launcher.runNext()).isTrue();

        // 제공자는 불렀고 결과 건수도 남지만, 저장된 것은 그대로다.
        assertThat(mock.priceCalls().size()).isGreaterThan(callsBefore);
        var view = queue.findRequest(dryRun, null).orElseThrow();
        assertThat(view.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(view.dryRun()).isTrue();
        assertThat(view.successCount()).isGreaterThanOrEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM price_snapshot")).isEqualTo(snapshots);
        assertThat(jdbc.sql("""
                                SELECT GROUP_CONCAT(CONCAT(HEX(instrument_id), ':', HEX(price_snapshot_id), ':',
                                    generation, ':', last_fetched_at) ORDER BY instrument_id)
                                FROM price_current
                                """)
                        .query(String.class)
                        .single())
                .isEqualTo(pointers);
        // 후속 요청도 만들지 않는다(dry-run 요청 하나만 늘었다).
        assertThat(count("SELECT COUNT(*) FROM job_request")).isEqualTo(requests + 1);
        assertThat(count("SELECT COUNT(*) FROM price_fetch_inflight")).isZero();

        // 실패 시나리오의 dry-run도 실패 시각을 남기지 않는다.
        mock.use(Scenario.PARTIAL_PRICES);
        UUID failingDryRun = enqueuePriceSync(true);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(failingDryRun)).isEqualTo(JobStatus.PARTIAL_FAILED);
        assertThat(count("SELECT COUNT(*) FROM price_current WHERE last_failure_at IS NOT NULL")).isZero();
    }

    @Test
    @DisplayName("AT-43 일부 종목 실패 → PARTIAL_FAILED (배치는 정상 종료)")
    void at43_partialFailureIsReportedSeparatelyFromBatchCompletion() {
        holdFixturePositions();
        mock.use(Scenario.PARTIAL_PRICES);
        UUID requestId = enqueuePriceSync(false);
        assertThat(launcher.runNext()).isTrue();

        var view = queue.findRequest(requestId, null).orElseThrow();
        assertThat(view.status()).isEqualTo(JobStatus.PARTIAL_FAILED);
        assertThat(view.failedCount()).isEqualTo(1);
        assertThat(view.successCount()).isGreaterThanOrEqualTo(2);
        // 배치 코드는 정상 종료했다. 데이터 결과는 따로 판단한다(D-18).
        assertThat(jdbc.sql("""
                                SELECT e.STATUS FROM BATCH_JOB_EXECUTION e
                                JOIN job_task_attempt a ON a.batch_job_execution_id = e.JOB_EXECUTION_ID
                                JOIN job_task t ON t.id = a.task_id WHERE t.job_request_id = ?
                                """)
                        .param(UuidV7.toBytes(requestId))
                        .query(String.class)
                        .single())
                .isEqualTo("COMPLETED");
        // 실패한 종목은 가격이 0이 되지 않고, 가격 없이 실패 시각만 남는다.
        UUID y = instrument("KHY");
        assertThat(marketData.priceQuotes(Set.of(y))).doesNotContainKey(y);
        assertThat(count("SELECT COUNT(*) FROM price_current WHERE instrument_id = ? AND last_failure_at IS NOT NULL",
                (Object) UuidV7.toBytes(y))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM price_snapshot WHERE price = 0")).isZero();

        // 키 만료는 재시도 없이 전체 실패다.
        mock.use(Scenario.AUTH_EXPIRED);
        mock.resetRecording();
        UUID failed = enqueuePriceSync(false);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(failed)).isEqualTo(JobStatus.FAILED);
        assertThat(mock.priceCalls()).hasSize(1);
    }

    @Test
    @DisplayName("AT-38 전체 시세 갱신은 동시에 하나만 돈다")
    void at38_onlyOnePriceSyncRunsAtATime() throws Exception {
        holdFixturePositions();
        UUID first = enqueuePriceSync(false);
        clock.advance(Duration.ofSeconds(1));
        UUID second = enqueuePriceSync(false);

        // 다른 갱신이 업무 잠금을 쥐고 있는 동안에는 시작하지 않는다. 실패가 아니라 대기다.
        String other = UUID.randomUUID().toString();
        assertThat(leases.acquire(LeaseStore.PRICE_SYNC, other, clock.instant(), Duration.ofSeconds(120))).isPresent();
        assertThat(launcher.runNext()).isFalse();
        assertThat(status(first)).isIn(JobStatus.QUEUED, JobStatus.RUNNING);
        assertThat(count("SELECT COUNT(*) FROM job_task WHERE status = 'QUEUED' AND job_request_id IN (?, ?)",
                UuidV7.toBytes(first), UuidV7.toBytes(second))).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM job_task_attempt a JOIN job_task t ON t.id = a.task_id "
                + "WHERE t.job_request_id IN (?, ?)", UuidV7.toBytes(first), UuidV7.toBytes(second))).isZero();
        assertThat(mock.priceCalls()).isEmpty();

        // 잠금이 풀리면 차례로 돈다. 두 스레드가 동시에 달려들어도 겹치지 않는다.
        leases.release(LeaseStore.PRICE_SYNC, other);
        mock.use(Scenario.SLOW_RESPONSE);
        mock.slowDelay(Duration.ofMillis(300));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> a = pool.submit(launcher::runNext);
            Future<Boolean> b = pool.submit(launcher::runNext);
            // 한쪽은 실행하고, 다른 쪽은 잠금 때문에 미룬다.
            assertThat(List.of(a.get(60, TimeUnit.SECONDS), b.get(60, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }
        mock.use(Scenario.NORMAL);
        assertThat(launcher.runNext()).isTrue();
        assertThat(status(first)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(status(second)).isEqualTo(JobStatus.SUCCEEDED);
        // 잠금 소유자가 바뀔 때마다 fencing token이 커졌다.
        assertThat(jdbc.sql("SELECT fencing_token FROM resource_lease WHERE resource_type = 'PRICE_SYNC'")
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(3);
    }

    @Test
    @DisplayName("AT-42 워커가 강제 종료되면 임대 만료 뒤 같은 대상을 이어서 실행한다")
    void at42_batchTaskIsRecoveredAfterAWorkerDies() {
        holdFixturePositions();
        UUID requestId = enqueuePriceSync(false);

        // 첫 워커가 대상을 가져가고 업무 잠금까지 잡은 뒤 죽었다.
        var claimed = queue.claimNext("dead-worker", clock.instant(), LightweightTaskRunner.LEASE,
                Set.of(ExecutionMode.SPRING_BATCH), 3).orElseThrow();
        leases.acquire(LeaseStore.PRICE_SYNC, requestId.toString(), clock.instant(), LightweightTaskRunner.LEASE);
        assertThat(status(requestId)).isEqualTo(JobStatus.RUNNING);
        assertThat(launcher.runNext()).isFalse();

        clock.advance(LightweightTaskRunner.LEASE.plusSeconds(1));
        assertThat(launcher.runNext()).isTrue();

        assertThat(status(requestId)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(jdbc.sql("""
                                SELECT GROUP_CONCAT(CONCAT(attempt_no, ':', COALESCE(error_code, 'OK')) ORDER BY attempt_no)
                                FROM job_task_attempt WHERE task_id = ?
                                """)
                        .param(UuidV7.toBytes(claimed.taskId()))
                        .query(String.class)
                        .single())
                .isEqualTo("1:LEASE_EXPIRED,2:OK");
        // 같은 taskId는 JobInstance 하나다.
        assertThat(count("""
                SELECT COUNT(DISTINCT e.JOB_INSTANCE_ID) FROM BATCH_JOB_EXECUTION e
                JOIN BATCH_JOB_EXECUTION_PARAMS p ON p.JOB_EXECUTION_ID = e.JOB_EXECUTION_ID
                WHERE p.PARAMETER_NAME = 'taskId' AND p.PARAMETER_VALUE = ?
                """, claimed.taskId().toString())).isEqualTo(1);
        // 죽었던 워커의 뒤늦은 결과는 반영되지 않는다.
        assertThat(queue.complete(claimed.taskId(), "dead-worker", claimed.attemptNo(), JobStatus.FAILED,
                        LightweightTaskRunner.counts(0, 0, 3, 0), "LATE", clock.instant()))
                .isFalse();
        assertThat(status(requestId)).isEqualTo(JobStatus.SUCCEEDED);

        // 세 번 연달아 죽으면 더 돌리지 않고 운영자 판단으로 넘긴다.
        UUID doomed = enqueuePriceSync(false);
        for (int i = 0; i < 3; i++) {
            assertThat(queue.claimNext("dead-worker", clock.instant(), LightweightTaskRunner.LEASE,
                            Set.of(ExecutionMode.SPRING_BATCH), 3))
                    .isPresent();
            clock.advance(LightweightTaskRunner.LEASE.plusSeconds(1));
        }
        assertThat(launcher.runNext()).isFalse();
        assertThat(status(doomed)).isEqualTo(JobStatus.RECOVERY_REQUIRED);
    }

    @Test
    @DisplayName("AT-41 23:59 KST 회차는 여러 번·동시에 기동해도 UTC 14:59 요청 1개, 누락은 48시간만 보충")
    void at41_dailyFiringIsRegisteredOnceAndOnlyFortyEightHoursAreCaughtUp() throws Exception {
        holdFixturePositions();
        byte[] scheduleId = jdbc.sql("SELECT id FROM job_schedule WHERE name = 'DAILY_PRICE_SYNC_KST'")
                .query(byte[].class)
                .single();
        // 이 테스트만의 기준 시각으로 스케줄을 맞춘다(다른 테스트·실제 시각과 무관하게).
        Instant activated = Instant.parse("2031-03-10T00:00:00Z");
        jdbc.sql("UPDATE job_schedule SET activated_at = ?, last_planned_at = NULL")
                .param(java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))
                .update();
        jdbc.sql("DELETE FROM job_schedule_firing WHERE scheduled_for >= ?")
                .param(java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))
                .update();

        // 이 테스트는 23:59 전체 갱신의 회차만 본다. 같은 시간대에 걸리는 국내 장 마감 뒤 종가 동기화(16:10)는 꺼 둔다.
        jdbc.sql("UPDATE job_schedule SET enabled = FALSE WHERE name = 'DAILY_CLOSE_SYNC_KR_KST'").update();

        // 23:59 KST 직전에는 아무것도 등록하지 않는다.
        clock.set(Instant.parse("2031-03-10T14:58:59Z"));
        assertThat(planner.planDue()).isEmpty();

        // 23:59:10 KST에 여러 스레드가 동시에 기동해도 요청은 하나다.
        clock.set(Instant.parse("2031-03-10T14:59:10Z"));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<List<UUID>>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                runs.add(pool.submit(planner::planDue));
            }
            int created = 0;
            for (Future<List<UUID>> run : runs) {
                created += run.get(60, TimeUnit.SECONDS).size();
            }
            assertThat(created).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(planner.planDue()).isEmpty();
        List<java.time.LocalDateTime> firings = jdbc.sql(
                        "SELECT scheduled_for FROM job_schedule_firing WHERE schedule_id = ? AND scheduled_for >= ?")
                .params(scheduleId, java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))
                .query(java.time.LocalDateTime.class)
                .list();
        assertThat(firings).containsExactly(java.time.LocalDateTime.of(LocalDate.parse("2031-03-10"), LocalTime.of(14, 59)));
        assertThat(count("""
                SELECT COUNT(*) FROM job_request r JOIN job_schedule_firing f ON f.job_request_id = r.id
                WHERE f.schedule_id = ? AND r.job_type = 'PRICE_SYNC' AND r.trigger_source = 'SCHEDULE'
                  AND r.execution_mode = 'SPRING_BATCH' AND r.actor_type = 'SYSTEM' AND r.status = 'QUEUED'
                  AND f.scheduled_for >= ?
                """, scheduleId, java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))).isEqualTo(1);

        // 등록된 요청은 실제로 실행된다.
        assertThat(launcher.runNext()).isTrue();
        assertThat(marketData.priceQuotes(Set.of(instrument("KHZ")))).containsKey(instrument("KHZ"));

        // 5일 동안 멈췄다 돌아오면 최근 48시간의 회차(2개)만 보충한다.
        clock.set(Instant.parse("2031-03-15T15:30:00Z"));
        planner.planDue();
        List<java.time.LocalDateTime> afterOutage = jdbc.sql("""
                        SELECT scheduled_for FROM job_schedule_firing
                        WHERE schedule_id = ? AND scheduled_for > ? ORDER BY scheduled_for
                        """)
                .params(scheduleId, java.time.LocalDateTime.of(LocalDate.parse("2031-03-10"), LocalTime.of(14, 59)))
                .query(java.time.LocalDateTime.class)
                .list();
        assertThat(afterOutage).containsExactly(
                java.time.LocalDateTime.of(LocalDate.parse("2031-03-14"), LocalTime.of(14, 59)),
                java.time.LocalDateTime.of(LocalDate.parse("2031-03-15"), LocalTime.of(14, 59)));
        // 종목 마스터 스케줄(07:30 KST = 전날 22:30 UTC)도 같은 방식으로 등록된다.
        assertThat(count("""
                SELECT COUNT(*) FROM job_schedule_firing f JOIN job_schedule s ON s.id = f.schedule_id
                WHERE s.name = 'DAILY_INSTRUMENT_SYNC' AND HOUR(f.scheduled_for) = 22 AND MINUTE(f.scheduled_for) = 30 AND f.scheduled_for >= ?
                """, java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))).isEqualTo(2);
    }

    @Test
    void scheduledSyncWithNothingToFetchIsCancelledWithAReason() {
        // 보유가 하나도 없게 만든다(다른 테스트의 보유를 보관 처리).
        jdbc.sql("UPDATE asset_account SET status = 'ARCHIVED'").update();
        Instant activated = Instant.parse("2032-05-01T00:00:00Z");
        jdbc.sql("UPDATE job_schedule SET activated_at = ?, last_planned_at = NULL")
                .param(java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))
                .update();
        // 이 테스트는 23:59 전체 갱신의 회차만 본다. 같은 시간대에 걸리는 국내 장 마감 뒤 종가 동기화(16:10)는 꺼 둔다.
        jdbc.sql("UPDATE job_schedule SET enabled = FALSE WHERE name = 'DAILY_CLOSE_SYNC_KR_KST'").update();
        clock.set(Instant.parse("2032-05-01T15:00:00Z"));

        List<UUID> created = planner.planDue();

        assertThat(created).hasSize(1);
        assertThat(jdbc.sql("SELECT CONCAT(status, ':', reason) FROM job_request WHERE id = ?")
                        .param(UuidV7.toBytes(created.get(0)))
                        .query(String.class)
                        .single())
                .isEqualTo("CANCELLED:NO_ELIGIBLE_TARGETS");
        assertThat(launcher.runNext()).isFalse();
        jdbc.sql("UPDATE asset_account SET status = 'ACTIVE'").update();
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({"KIS, PROVIDER_NOT_IMPLEMENTED", "LS_SEC, SECRET_NOT_FOUND"})
    void unusableProviderStopsTheWorkerInsteadOfPretendingToWork(String provider, String reason) {
        assertThatThrownBy(() -> new SpringApplicationBuilder(WorkerApplication.class)
                        // 인수로 준다. 셸에 .env가 export돼 있어도 그 값을 집어 쓰지 않게 한다.
                        .run(
                                "--APP_ENV=test",
                                "--MARKET_DATA_PROVIDER=" + provider,
                                "--MARKET_DATA_APP_KEY_REF=file:/no/such/key",
                                "--kharmine.worker.loops-enabled=false",
                                "--DB_URL=" + KharmineMySql.jdbcUrl(),
                                "--DB_USERNAME=" + KharmineMySql.username(),
                                "--DB_PASSWORD=" + KharmineMySql.password()))
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .rootCause()
                .hasMessageContaining(reason);
    }

    // --- M9 일별 종가 (ADR 0041) ---

    /** 국내 세 종목에 더해 다른 사용자가 미국 종목 KHUS를 보유하게 한다. */
    private void holdFixturePositionsWithUs() {
        holdFixturePositions();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        UUID user = provisioning
                .ensureActiveUser("worker-us-" + suffix + "@example.com", "u" + suffix, "worker test passphrase")
                .userId();
        UUID account = accounts.create(user, "미국 종목", null, null, false).id();
        ledger.record(user, new TransactionInput(
                account,
                new LedgerLine(EntryType.OPENING_POSITION, LocalDate.parse("2026-12-01"), instrument("KHUS"), "USD",
                        new BigDecimal("3"), null, null, null, null, false, null, null),
                null));
    }

    /** 다른 테스트는 국내 세 종목만 보유한다고 본다. 미국 종목 계좌를 치워 둔다. */
    @org.junit.jupiter.api.AfterEach
    void archiveUsAccount() {
        jdbc.sql("UPDATE asset_account SET status = 'ARCHIVED' WHERE name = '미국 종목'").update();
        jdbc.sql("UPDATE job_schedule SET enabled = TRUE WHERE name = 'DAILY_CLOSE_SYNC_KR_KST'").update();
    }

    private UUID runDailyCloseSync() {
        UUID request = enqueue(JobType.DAILY_CLOSE_SYNC, false,
                List.of(new NewTask(ids.next(), "SYSTEM", "DAILY_CLOSE_SYNC", "{}")));
        assertThat(launcher.runNext()).isTrue();
        return request;
    }

    private String lastClose(String symbol) {
        return jdbc.sql("SELECT CAST(MAX(trade_date) AS CHAR) FROM daily_close WHERE instrument_id = ?")
                .param(UuidV7.toBytes(instrument(symbol)))
                .query(String.class)
                .single();
    }

    @Test
    @DisplayName("AT-128 일별 종가는 장이 끝난 날만 저장하고, 다시 받으면 덮어쓴다")
    void at128_dailyClosesAreStoredOnlyAfterTheMarketCloses() {
        // 2026-12-30(수) 16:00 한국 시각: 국내 12-30은 끝났고, 미국 12-30은 아직 열리지도 않았다.
        clock.set(Instant.parse("2026-12-30T07:00:00Z"));
        holdFixturePositionsWithUs();
        jdbc.sql("DELETE FROM daily_close").update();

        assertThat(status(runDailyCloseSync())).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(lastClose("KHX")).isEqualTo("2026-12-30");
        assertThat(lastClose("KHUS")).isEqualTo("2026-12-29");
        assertThat(count("SELECT COUNT(*) FROM daily_close WHERE DAYOFWEEK(trade_date) IN (1, 7)")).isZero();
        assertThat(count("SELECT COUNT(*) FROM daily_close WHERE price_source <> 'MOCK' OR close_price <= 0")).isZero();
        // 처음 받는 종목은 과거 약 2년 치.
        assertThat(count("SELECT COUNT(*) FROM daily_close WHERE instrument_id = ? AND trade_date < '2025-06-01'",
                UuidV7.toBytes(instrument("KHX")))).isPositive();
        int rows = count("SELECT COUNT(*) FROM daily_close");

        // 다음 날 아침 09:00 한국 시각: 미국 12-30이 끝났다. 그사이 고쳐진 값은 다시 받아 덮어쓴다.
        jdbc.sql("UPDATE daily_close SET close_price = 1 WHERE instrument_id = ? AND trade_date = '2026-12-29'")
                .param(UuidV7.toBytes(instrument("KHX")))
                .update();
        clock.set(Instant.parse("2026-12-31T00:00:00Z"));
        assertThat(status(runDailyCloseSync())).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(lastClose("KHUS")).isEqualTo("2026-12-30");
        assertThat(lastClose("KHX")).isEqualTo("2026-12-30");
        assertThat(count("SELECT COUNT(*) FROM daily_close WHERE close_price = 1")).isZero();
        assertThat(count("SELECT COUNT(*) FROM daily_close")).isEqualTo(rows + 1);
    }

    @Test
    @DisplayName("AT-128 한 종목이 실패해도 나머지 종가는 받고, 인증 실패면 멈춘다")
    void at128_oneFailingInstrumentDoesNotStopTheOthers() {
        clock.set(Instant.parse("2026-12-30T07:00:00Z"));
        holdFixturePositionsWithUs();
        jdbc.sql("DELETE FROM daily_close").update();
        int targets = marketData.allHeldInstrumentIds().size();

        mock.use(Scenario.TIMEOUT_ONCE);
        assertThat(status(runDailyCloseSync())).isEqualTo(JobStatus.PARTIAL_FAILED);
        assertThat(count("SELECT COUNT(DISTINCT instrument_id) FROM daily_close")).isEqualTo(targets - 1);

        jdbc.sql("DELETE FROM daily_close").update();
        mock.use(Scenario.AUTH_EXPIRED);
        assertThat(status(runDailyCloseSync())).isEqualTo(JobStatus.FAILED);
        assertThat(count("SELECT COUNT(*) FROM daily_close")).isZero();
    }

    @Test
    @DisplayName("AT-128 일별 종가 동기화는 매일 08:00(미국 장 뒤)과 16:10(국내 장 뒤) 한국 시각에 한 번씩 등록된다")
    void at128_dailyCloseSyncIsScheduledOnceADay() {
        holdFixturePositions();
        assertThat(jdbc.sql("""
                        SELECT CONCAT(name, ' ', job_type, ' ', local_run_time, ' ', timezone, ' ', enabled)
                        FROM job_schedule WHERE job_type = 'DAILY_CLOSE_SYNC' ORDER BY local_run_time
                        """).query(String.class).list())
                .containsExactly(
                        "DAILY_CLOSE_SYNC_KST DAILY_CLOSE_SYNC 08:00:00 Asia/Seoul 1",
                        "DAILY_CLOSE_SYNC_KR_KST DAILY_CLOSE_SYNC 16:10:00 Asia/Seoul 1");
        Instant activated = Instant.parse("2033-01-10T00:00:00Z");
        jdbc.sql("UPDATE job_schedule SET activated_at = ?, last_planned_at = NULL")
                .param(java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC))
                .update();
        String created = "SELECT COUNT(*) FROM job_request WHERE job_type = 'DAILY_CLOSE_SYNC' AND created_at >= ?";
        java.time.LocalDateTime since = java.time.LocalDateTime.ofInstant(activated, ZoneOffset.UTC);
        // 16:10 한국 시각 = 07:10Z, 08:00 한국 시각 = 전날 23:00Z.
        clock.set(Instant.parse("2033-01-10T07:09:59Z"));
        planner.planDue();
        assertThat(count(created, since)).isZero();
        clock.set(Instant.parse("2033-01-10T07:10:10Z"));
        planner.planDue();
        planner.planDue();
        assertThat(count(created, since)).isEqualTo(1);
        clock.set(Instant.parse("2033-01-10T22:59:59Z"));
        planner.planDue();
        assertThat(count(created, since)).isEqualTo(1);
        clock.set(Instant.parse("2033-01-10T23:00:10Z"));
        planner.planDue();
        planner.planDue();
        assertThat(count(created, since)).isEqualTo(2);
    }
}
