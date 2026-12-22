package com.kharmine.worker.batch;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ClaimedTask;
import com.kharmine.common.application.jobs.LeaseStore;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.application.marketdata.InstrumentSynchronizer;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.worker.WorkerConfiguration.WorkerIdentity;
import java.time.Clock;
import java.util.UUID;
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
                    () -> queue.heartbeat(task.taskId(), identity.id(), clock.instant(), LightweightTaskRunner.LEASE)
                            && leases.acquire(LeaseStore.PRICE_SYNC, leaseOwner, clock.instant(),
                                            LightweightTaskRunner.LEASE)
                                    .isPresent());
            if (!task.dryRun()) {
                // 가격이 바뀐 포트폴리오의 재계산 요청을 남긴 뒤에 이 단계를 끝낸다(실패하면 단계가 다시 돈다).
                recalculations.afterPriceUpdate(parameters.instrumentIds(), parameters.currencies());
                badges.requestRebuildAfterPriceUpdate(parameters.instrumentIds(), parameters.currencies());
            }
            running.finish(task.taskId(), outcome);
            return RepeatStatus.FINISHED;
        };
        return new JobBuilder(PRICE_SYNC_JOB, jobRepository)
                .start(new StepBuilder("fetchPrices", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    @Bean(INSTRUMENT_SYNC_JOB)
    Job instrumentSyncJob(
            JobRepository jobRepository, RunningTasks running, InstrumentSynchronizer synchronizer, JobQueue queue) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = begin(contribution, running, queue);
            running.finish(task.taskId(), synchronizer.sync(task.dryRun()));
            return RepeatStatus.FINISHED;
        };
        return new JobBuilder(INSTRUMENT_SYNC_JOB, jobRepository)
                .start(new StepBuilder("syncInstruments", jobRepository)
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
            running.finish(
                    task.taskId(),
                    new Outcome(
                            result.deleted() + result.failed(), result.deleted(), result.failed(), 0,
                            result.failed() > 0 ? "REPORT_STORAGE_UNAVAILABLE" : null));
            return RepeatStatus.FINISHED;
        };
        return new JobBuilder(REPORT_STORAGE_GC_JOB, jobRepository)
                .start(new StepBuilder("deleteReportObjects", jobRepository)
                        .tasklet(tasklet, new ResourcelessTransactionManager())
                        .build())
                .build();
    }

    /** 이 실행이 맡은 대상을 찾고, 생성된 JobExecution ID를 시도 기록에 남긴다. */
    private static ClaimedTask begin(StepContribution contribution, RunningTasks running, JobQueue queue) {
        var stepExecution = contribution.getStepExecution();
        UUID taskId = UUID.fromString(stepExecution.getJobExecution().getJobParameters().getString("taskId"));
        ClaimedTask task = running.task(taskId);
        queue.attachBatchExecution(task.taskId(), task.attemptNo(), stepExecution.getJobExecution().getId());
        return task;
    }
}
