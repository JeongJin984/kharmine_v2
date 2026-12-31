package com.kharmine.worker.batch;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ClaimedTask;
import com.kharmine.common.application.jobs.LeaseStore;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.application.marketdata.DailyCloseSynchronizer;
import com.kharmine.common.application.marketdata.InstrumentSynchronizer;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.worker.WorkerConfiguration.WorkerIdentity;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Batch 작업 (ARCH 12.1). task 하나 = JobInstance 하나이고 identifying 파라미터는 {@code taskId} 하나다.
 * 대상 목록·금융값은 Batch 파라미터에 넣지 않고 {@code job_task.fixed_parameters}에서 읽는다(DB 9.2).
 *
 * <p>단계는 업무 쓰기를 하나의 긴 트랜잭션으로 묶지 않는다(제공자 호출 동안 DB 트랜잭션을 열어 두지 않는다).
 * 가격 반영은 종목마다 저장소가 짧은 트랜잭션으로 처리한다. 배치가 정상 종료했는지와 데이터가 다 받아졌는지는
 * 따로 판단한다(D-18): 일부 종목이 실패해도 배치는 COMPLETED이고 대상은 PARTIAL_FAILED가 된다.
 */
@Configuration(proxyBeanMethods = false)
public class BatchJobsConfiguration {

    public static final String PRICE_SYNC_JOB = "priceSyncJob";
    public static final String INSTRUMENT_SYNC_JOB = "instrumentSyncJob";
    public static final String REPORT_STORAGE_GC_JOB = "reportStorageGcJob";
    public static final String DAILY_CLOSE_SYNC_JOB = "dailyCloseSyncJob";
    /** 운영자 수동 실행(대량 재계산·라벨, DB 9.1). task 하나 = 포트폴리오·사용자 하나. */
    public static final String PORTFOLIO_RECALCULATE_JOB = "portfolioRecalculateJob";
    public static final String BADGE_REBUILD_JOB = "badgeRebuildJob";
    private static final Pattern AT = Pattern.compile("\"at\"\\s*:\\s*\"([^\"]+)\"");
    /** 한 번 실행에 지우는 파일 수 상한. 남은 것은 다음 날 지운다. */
    private static final int GC_BATCH = 5_000;

    @Bean(PRICE_SYNC_JOB)
    Job priceSyncJob(
            JobRepository jobRepository, RunningTasks running, PriceFetcher fetcher, JobQueue queue,
            LeaseStore leases, Clock clock, WorkerIdentity identity, RecalculationRequests recalculations,
            BadgeService badges) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            PriceTaskParameters parameters = PriceTaskParameters.fromJson(task.fixedParametersJson());
            String leaseOwner = task.requestId().toString();
            // 매일 전체 갱신은 캐시를 보지 않는다. 결과를 반영하기 직전마다 큐 임대와 업무 잠금을 아직 갖고 있는지 본다.
            Outcome outcome = fetcher.fetch(
                    task.requestId(), parameters.instrumentIds(), parameters.currencies(), false, task.dryRun(),
                    () -> !running.stopRequested(task.taskId())
                            && queue.heartbeat(task.taskId(), identity.id(), clock.instant(), LightweightTaskRunner.LEASE)
                            && leases.acquire(LeaseStore.PRICE_SYNC, leaseOwner, clock.instant(),
                                            LightweightTaskRunner.LEASE)
                                    .isPresent());
            if (!task.dryRun()) {
                // 가격이 바뀐 포트폴리오의 재계산 요청을 남긴 뒤에 이 단계를 끝낸다(실패하면 단계가 다시 돈다).
                recalculations.afterPriceUpdate(parameters.instrumentIds(), parameters.currencies());
                badges.requestRebuildAfterPriceUpdate(parameters.instrumentIds(), parameters.currencies());
            }
            return finish(running, task, outcome);
        };
        return new JobBuilder(PRICE_SYNC_JOB, jobRepository)
                .start(new StepBuilder("fetchPrices", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    @Bean(INSTRUMENT_SYNC_JOB)
    Job instrumentSyncJob(
            JobRepository jobRepository, RunningTasks running, InstrumentSynchronizer synchronizer, JobQueue queue,
            Clock clock, WorkerIdentity identity) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            return finish(running, task, synchronizer.sync(
                    task.dryRun(),
                    () -> !running.stopRequested(task.taskId())
                            && queue.heartbeat(task.taskId(), identity.id(), clock.instant(), LightweightTaskRunner.LEASE)));
        };
        return new JobBuilder(INSTRUMENT_SYNC_JOB, jobRepository)
                .start(new StepBuilder("syncInstruments", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    /** 일별 종가 (ADR 0041). 종목마다 짧게 저장하므로 중간에 멈춰도 받은 것은 남는다. 재계산을 요청하지 않는다. */
    @Bean(DAILY_CLOSE_SYNC_JOB)
    Job dailyCloseSyncJob(
            JobRepository jobRepository, RunningTasks running, DailyCloseSynchronizer synchronizer, JobQueue queue,
            Clock clock, WorkerIdentity identity) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            return finish(running, task, synchronizer.sync(
                    task.dryRun(),
                    () -> !running.stopRequested(task.taskId())
                            && queue.heartbeat(task.taskId(), identity.id(), clock.instant(), LightweightTaskRunner.LEASE)));
        };
        return new JobBuilder(DAILY_CLOSE_SYNC_JOB, jobRepository)
                .start(new StepBuilder("syncDailyCloses", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    @Bean(REPORT_STORAGE_GC_JOB)
    Job reportStorageGcJob(
            JobRepository jobRepository, RunningTasks running, ReportObjects objects, JobQueue queue) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            if (task.dryRun()) {
                running.finish(task.taskId(), new Outcome(0, 0, 0, 0, null));
                return RepeatStatus.FINISHED;
            }
            ReportObjects.GcResult result = objects.collectGarbage(GC_BATCH);
            return finish(running, task, new Outcome(
                    result.deleted() + result.failed(), result.deleted(), result.failed(), 0,
                    result.failed() > 0 ? "REPORT_STORAGE_UNAVAILABLE" : null));
        };
        return new JobBuilder(REPORT_STORAGE_GC_JOB, jobRepository)
                .start(new StepBuilder("deleteReportObjects", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    /**
     * 운영자 수동 재계산 (admin SPEC A6). 저장된 입력만 쓰고 제공자를 부르지 않는다. 검증 전용 실행은 계산만 하고 저장하지
     * 않는다. {@code basis=AT}면 지정 시각의 입력으로 과거 평가를 다시 만든다(자료가 없으면 실패).
     */
    @Bean(PORTFOLIO_RECALCULATE_JOB)
    Job portfolioRecalculateJob(
            JobRepository jobRepository, RunningTasks running, PortfolioEvaluator evaluator, JobQueue queue) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            UUID portfolioId = RecalculationRequests.portfolioIdOf(task.fixedParametersJson());
            Matcher at = AT.matcher(task.fixedParametersJson());
            boolean found;
            String errorCode = null;
            try {
                if (task.dryRun()) {
                    found = evaluator.verify(portfolioId);
                } else if (at.find()) {
                    found = evaluator.recalculateAtAsSystem(portfolioId, Instant.parse(at.group(1))).isPresent();
                } else {
                    found = evaluator.recalculate(portfolioId).isPresent();
                }
            } catch (com.kharmine.common.domain.error.DomainException e) {
                found = true;
                errorCode = e.code().name();
            }
            Outcome outcome = errorCode != null
                    ? new Outcome(1, 0, 1, 0, errorCode)
                    : new Outcome(1, found ? 1 : 0, 0, found ? 0 : 1, found ? null : "RESOURCE_NOT_FOUND");
            return finish(running, task, outcome);
        };
        return new JobBuilder(PORTFOLIO_RECALCULATE_JOB, jobRepository)
                .start(new StepBuilder("recalculatePortfolio", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    /** 운영자 수동 라벨 재생성. 저장된 보유·가격만 쓴다. 검증 전용 실행은 라벨을 바꾸지 않는다(INV-19). */
    @Bean(BADGE_REBUILD_JOB)
    Job badgeRebuildJob(JobRepository jobRepository, RunningTasks running, BadgeService badges, JobQueue queue) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            UUID userId = BadgeService.userIdOf(task.fixedParametersJson());
            if (!task.dryRun()) {
                badges.rebuild(userId);
            }
            return finish(running, task, new Outcome(1, task.dryRun() ? 0 : 1, 0, task.dryRun() ? 1 : 0, null));
        };
        return new JobBuilder(BADGE_REBUILD_JOB, jobRepository)
                .start(new StepBuilder("rebuildBadges", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    /**
     * 단계의 업무 결과를 남긴다. 업무상 실패(모든 대상 실패)면 예외로 실행을 FAILED로 끝내 같은 taskId로 재시작할 수 있게
     * 한다(완료된 JobInstance는 다시 실행되지 않는다). 일부만 실패하면 실행은 COMPLETED이고 대상은 PARTIAL_FAILED다.
     */
    static RepeatStatus finish(RunningTasks running, ClaimedTask task, Outcome outcome) {
        running.finish(task.taskId(), outcome);
        if (running.stopRequested(task.taskId())) {
            // 운영자 중지: 실행이 COMPLETED로 끝나면 같은 taskId로 재시작할 수 없으므로 실패로 끝낸다(실행기가 STOPPED로 기록).
            throw new TaskFailed("STOPPED");
        }
        if (LightweightTaskRunner.statusOf(outcome) == com.kharmine.common.application.jobs.JobQueue.JobStatus.FAILED) {
            throw new TaskFailed(outcome.errorCode());
        }
        return RepeatStatus.FINISHED;
    }

    /** 업무상 실패를 Batch 실행 실패로 알린다. 메시지에 금융값·키를 넣지 않는다(오류 코드만). */
    static final class TaskFailed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TaskFailed(String errorCode) {
            super("TASK_FAILED:" + errorCode, null, false, false);
        }
    }

    /** 이 실행이 맡은 대상을 찾고, 생성된 JobExecution ID를 시도 기록에 남긴다. */
    static ClaimedTask begin(StepContribution contribution, RunningTasks running, JobQueue queue) {
        var stepExecution = contribution.getStepExecution();
        UUID taskId = UUID.fromString(stepExecution.getJobExecution().getJobParameters().getString("taskId"));
        ClaimedTask task = running.task(taskId);
        queue.attachBatchExecution(task.taskId(), task.attemptNo(), stepExecution.getJobExecution().getId());
        return task;
    }
}
