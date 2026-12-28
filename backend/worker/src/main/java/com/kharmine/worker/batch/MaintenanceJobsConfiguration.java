package com.kharmine.worker.batch;

import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.identity.WithdrawalService;
import com.kharmine.common.application.jobs.HousekeepingService;
import com.kharmine.common.application.jobs.HousekeepingService.BatchMetadata;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ClaimedTask;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.worker.WorkerConfiguration.WorkerIdentity;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.batch.infrastructure.support.transaction.ResourcelessTransactionManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 탈퇴 처리와 야간 정리 (ARCH 12장). 업무 트랜잭션은 각 유스케이스가 연다. */
@Configuration(proxyBeanMethods = false)
public class MaintenanceJobsConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceJobsConfiguration.class);

    public static final String ACCOUNT_DELETION_JOB = "accountDeletionJob";
    public static final String HOUSEKEEPING_JOB = "housekeepingJob";

    /** 탈퇴 요청 하나 = task 하나. 실패하면 아무것도 지우지 않은 상태로 남고 운영자가 재시작한다. */
    @Bean(ACCOUNT_DELETION_JOB)
    Job accountDeletionJob(
            JobRepository jobRepository, RunningTasks running, WithdrawalService withdrawals, JobQueue queue) {
        Tasklet tasklet = (contribution, chunkContext) -> {
            ClaimedTask task = BatchJobsConfiguration.begin(contribution, running, queue);
            UUID userId = BadgeService.userIdOf(task.fixedParametersJson());
            Outcome outcome;
            try {
                boolean erased = !task.dryRun() && withdrawals.erase(userId);
                outcome = new Outcome(1, erased ? 1 : 0, 0, erased ? 0 : 1, null);
            } catch (RuntimeException e) {
                String code = e instanceof DomainException domain ? domain.code().name() : "INTERNAL_ERROR";
                // 예외 메시지에는 SQL 값이 섞일 수 있어 종류만 남긴다.
                log.error("Account deletion failed. taskId={} type={}", task.taskId(), e.getClass().getName());
                withdrawals.recordFailure(userId, code);
                outcome = new Outcome(1, 0, 1, 0, code);
            }
            return BatchJobsConfiguration.finish(running, task, outcome);
        };
        return new JobBuilder(ACCOUNT_DELETION_JOB, jobRepository)
                .start(step(jobRepository, "eraseUserData", tasklet))
                .build();
    }

    /** 단계별 처리 건수는 단계 실행의 write count로 남아 실행 기록 화면에서 보인다. */
    @Bean(HOUSEKEEPING_JOB)
    Job housekeepingJob(
            JobRepository jobRepository, RunningTasks running, HousekeepingService housekeeping, JobQueue queue,
            Clock clock, WorkerIdentity identity) {
        BatchMetadata metadata = executionIds -> {
            Map<Long, JobInstance> instances = new LinkedHashMap<>();
            for (Long executionId : executionIds) {
                JobExecution execution = jobRepository.getJobExecution(executionId);
                if (execution != null) {
                    instances.putIfAbsent(execution.getJobInstance().getId(), execution.getJobInstance());
                }
            }
            instances.values().forEach(jobRepository::deleteJobInstance);
        };
        Map<String, ToIntFunction<BooleanSupplier>> work = new LinkedHashMap<>();
        work.put("verifyHoldings", housekeeping::verifyHoldings);
        work.put("purgeFinishedJobs", keepGoing -> housekeeping.purgeFinishedJobs(metadata, keepGoing));
        work.put("deleteExpiredRecords", keepGoing -> housekeeping.deleteExpiredRecords());
        work.put("deleteStaleSessions", keepGoing -> housekeeping.deleteStaleSessionActivities());

        String last = "deleteStaleSessions";
        org.springframework.batch.core.job.builder.SimpleJobBuilder builder = null;
        for (Map.Entry<String, ToIntFunction<BooleanSupplier>> entry : work.entrySet()) {
            Tasklet tasklet = (contribution, chunkContext) -> {
                ClaimedTask task = BatchJobsConfiguration.begin(contribution, running, queue);
                BooleanSupplier keepGoing = () -> !running.stopRequested(task.taskId())
                        && queue.heartbeat(task.taskId(), identity.id(), clock.instant(), LightweightTaskRunner.LEASE);
                if (!task.dryRun()) {
                    if (!keepGoing.getAsBoolean()) {
                        throw new BatchJobsConfiguration.TaskFailed("STOPPED");
                    }
                    contribution.incrementWriteCount(entry.getValue().applyAsInt(keepGoing));
                }
                if (!entry.getKey().equals(last)) {
                    return RepeatStatus.FINISHED;
                }
                long handled = contribution.getWriteCount();
                for (StepExecution done : contribution.getStepExecution().getJobExecution().getStepExecutions()) {
                    handled += done.getWriteCount();
                }
                int count = Math.toIntExact(handled);
                return BatchJobsConfiguration.finish(running, task, new Outcome(count, count, 0, 0, null));
            };
            Step step = step(jobRepository, entry.getKey(), tasklet);
            builder = builder == null ? new JobBuilder(HOUSEKEEPING_JOB, jobRepository).start(step) : builder.next(step);
        }
        return builder.build();
    }

    private static Step step(JobRepository jobRepository, String name, Tasklet tasklet) {
        return new StepBuilder(name, jobRepository).tasklet(tasklet, new ResourcelessTransactionManager()).build();
    }
}
