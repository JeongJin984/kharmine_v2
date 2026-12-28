package com.kharmine.common.application.jobs;

import com.kharmine.common.application.jobs.JobQueue.ClaimedTask;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LIGHTWEIGHT 작업(화면 시세 갱신)을 큐에서 하나 가져와 처리한다. Spring Batch를 거치지 않고 결과를
 * {@code job_task_attempt}에 남긴다 (ARCH 12.1). worker 프로세스의 폴링 루프가 부른다.
 * 큐 행 잠금을 잡은 채로 제공자를 부르지 않는다(claim은 짧은 트랜잭션).
 */
public class LightweightTaskRunner {

    private static final Logger log = LoggerFactory.getLogger(LightweightTaskRunner.class);

    /** 임대 120초 (ARCH 12.3). */
    public static final Duration LEASE = Duration.ofSeconds(120);

    private final JobQueue queue;
    private final PriceFetcher fetcher;
    private final PortfolioEvaluator evaluator;
    private final RecalculationRequests recalculations;
    private final BadgeService badges;
    private final Clock clock;
    private final String workerId;

    public LightweightTaskRunner(
            JobQueue queue, PriceFetcher fetcher, PortfolioEvaluator evaluator, RecalculationRequests recalculations,
            BadgeService badges, Clock clock, String workerId) {
        this.badges = badges;
        this.queue = queue;
        this.fetcher = fetcher;
        this.evaluator = evaluator;
        this.recalculations = recalculations;
        this.clock = clock;
        this.workerId = workerId;
    }

    /** @return 처리한 작업이 있으면 true */
    public boolean runNext() {
        Optional<ClaimedTask> claimed = queue.claimNext(
                workerId, clock.instant(), LEASE, Set.of(ExecutionMode.LIGHTWEIGHT), PriceFetcher.MAX_ATTEMPTS);
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedTask task = claimed.get();
        long startedAt = System.nanoTime();
        JobStatus status;
        String counts = counts(0, 0, 0, 0);
        String errorCode = null;
        try {
            if (task.type() == JobType.PORTFOLIO_RECALCULATE) {
                // 저장된 입력만으로 계산한다. 제공자를 부르지 않는다.
                boolean found = !task.dryRun()
                        && evaluator.recalculate(RecalculationRequests.portfolioIdOf(task.fixedParametersJson()))
                                .isPresent();
                counts = counts(1, found ? 1 : 0, 0, found ? 0 : 1);
                status = JobStatus.SUCCEEDED;
            } else if (task.type() == JobType.BADGE_REBUILD) {
                // 저장된 보유·가격만으로 계산한다. 검증 전용 실행은 라벨을 바꾸지 않는다(INV-19).
                if (!task.dryRun()) {
                    badges.rebuild(BadgeService.userIdOf(task.fixedParametersJson()));
                }
                counts = counts(1, task.dryRun() ? 0 : 1, 0, task.dryRun() ? 1 : 0);
                status = JobStatus.SUCCEEDED;
            } else if (task.type() != JobType.PRICE_REFRESH) {
                // 아직 구현되지 않은 유형을 성공으로 처리하지 않는다.
                status = JobStatus.FAILED;
                errorCode = "UNSUPPORTED_JOB_TYPE";
            } else {
                PriceTaskParameters parameters = PriceTaskParameters.fromJson(task.fixedParametersJson());
                Outcome outcome = fetcher.fetch(
                        task.requestId(), parameters.instrumentIds(), parameters.currencies(), true, task.dryRun(),
                        () -> queue.heartbeat(task.taskId(), workerId, clock.instant(), LEASE));
                if (!task.dryRun()) {
                    // 시세가 바뀐 포트폴리오의 재계산 요청을 남긴 뒤에야 이 작업을 끝낸다.
                    // 그 사이 워커가 죽으면 임대가 끝나 이 작업이 다시 돌고, 요청도 다시 남는다.
                    recalculations.afterPriceUpdate(parameters.instrumentIds(), parameters.currencies());
                    badges.requestRebuildAfterPriceUpdate(parameters.instrumentIds(), parameters.currencies());
                }
                counts = counts(outcome.target(), outcome.success(), outcome.failed(), outcome.skipped());
                errorCode = outcome.errorCode();
                status = statusOf(outcome);
            }
        } catch (RuntimeException e) {
            // 금융 payload나 키가 섞일 수 있어 예외 종류만 남긴다.
            log.error("Lightweight task failed. taskId={} type={}", task.taskId(), e.getClass().getName());
            if (task.type() == JobType.PORTFOLIO_RECALCULATE) {
                Telemetry.valuationFailed();
            }
            status = JobStatus.FAILED;
            errorCode = "INTERNAL_ERROR";
        }
        Telemetry.jobTaskDuration(task.type().name(), status.name(), Duration.ofNanos(System.nanoTime() - startedAt));
        queue.complete(task.taskId(), workerId, task.attemptNo(), status, counts, errorCode, clock.instant());
        return true;
    }

    public static JobStatus statusOf(Outcome outcome) {
        if (outcome.nothingFailed()) {
            return JobStatus.SUCCEEDED;
        }
        boolean someWorked = outcome.success() + outcome.skipped() > 0;
        return someWorked && !"LEASE_LOST".equals(outcome.errorCode()) ? JobStatus.PARTIAL_FAILED : JobStatus.FAILED;
    }

    public static String counts(int target, int success, int failed, int skipped) {
        return "{\"target\":" + target + ",\"success\":" + success + ",\"failed\":" + failed + ",\"skipped\":"
                + skipped + "}";
    }
}
