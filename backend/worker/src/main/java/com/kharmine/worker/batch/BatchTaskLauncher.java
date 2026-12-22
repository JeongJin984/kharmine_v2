package com.kharmine.worker.batch;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ClaimedTask;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.LeaseStore;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.worker.WorkerConfiguration.WorkerIdentity;
import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * SPRING_BATCH 작업을 큐에서 하나 가져와 실행한다 (ARCH 12.1).
 *
 * <p>흐름: 큐 claim(짧은 트랜잭션, 커밋) → 업무 잠금 확인 → {@code JobOperator.start(job, {taskId})} →
 * 끝나면 배치 상태와 업무 결과를 대상·요청 상태로 옮긴다. 큐 행 잠금을 잡은 채로 Job을 돌리지 않는다.
 * 같은 taskId로 다시 실행하면 같은 JobInstance의 새 JobExecution이 된다(재시작).
 */
@Component
public class BatchTaskLauncher {

    private static final Logger log = LoggerFactory.getLogger(BatchTaskLauncher.class);

    private final JobQueue queue;
    private final LeaseStore leases;
    private final JobOperator jobOperator;
    private final JobRepository jobRepository;
    private final RunningTasks running;
    private final Clock clock;
    private final String workerId;
    private final Map<JobType, Job> jobs;

    BatchTaskLauncher(
            JobQueue queue,
            LeaseStore leases,
            JobOperator jobOperator,
            JobRepository jobRepository,
            RunningTasks running,
            Clock clock,
            WorkerIdentity identity,
            @Qualifier(BatchJobsConfiguration.PRICE_SYNC_JOB) Job priceSyncJob,
            @Qualifier(BatchJobsConfiguration.INSTRUMENT_SYNC_JOB) Job instrumentSyncJob,
            @Qualifier(BatchJobsConfiguration.REPORT_STORAGE_GC_JOB) Job reportStorageGcJob) {
        this.queue = queue;
        this.leases = leases;
        this.jobOperator = jobOperator;
        this.jobRepository = jobRepository;
        this.running = running;
        this.clock = clock;
        this.workerId = identity.id();
        this.jobs = Map.of(
                JobType.PRICE_SYNC, priceSyncJob,
                JobType.INSTRUMENT_SYNC, instrumentSyncJob,
                JobType.REPORT_STORAGE_GC, reportStorageGcJob);
    }

    /** @return 대상을 하나 처리했으면 true. 가져올 것이 없거나 업무 잠금 때문에 미뤘으면 false */
    public boolean runNext() {
        Optional<ClaimedTask> claimed = queue.claimNext(
                workerId, clock.instant(), LightweightTaskRunner.LEASE, Set.of(ExecutionMode.SPRING_BATCH),
                PriceFetcher.MAX_ATTEMPTS);
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedTask task = claimed.get();
        String leaseOwner = task.requestId().toString();
        if (task.type() == JobType.PRICE_SYNC
                && leases.acquire(LeaseStore.PRICE_SYNC, leaseOwner, clock.instant(), LightweightTaskRunner.LEASE)
                        .isEmpty()) {
            // 다른 전체 갱신이 돌고 있다. 실패가 아니라 대기다. 큐로 돌려놓고 나중에 다시 가져온다.
            queue.release(task.taskId(), workerId, task.attemptNo(), clock.instant());
            return false;
        }

        JobStatus status;
        String counts = LightweightTaskRunner.counts(0, 0, 0, 0);
        String errorCode = null;
        Job job = jobs.get(task.type());
        running.start(task);
        try {
            if (job == null) {
                // 아직 구현되지 않은 유형을 성공으로 처리하지 않는다.
                status = JobStatus.FAILED;
                errorCode = "UNSUPPORTED_JOB_TYPE";
            } else {
                JobExecution execution = start(job, parameters(task));
                Outcome outcome = running.outcome(task.taskId());
                if (execution.getStatus() == BatchStatus.COMPLETED && outcome != null) {
                    status = LightweightTaskRunner.statusOf(outcome);
                    counts = LightweightTaskRunner.counts(
                            outcome.target(), outcome.success(), outcome.failed(), outcome.skipped());
                    errorCode = outcome.errorCode();
                } else {
                    status = JobStatus.FAILED;
                    errorCode = "BATCH_" + execution.getStatus().name();
                }
            }
        } catch (JobInstanceAlreadyCompleteException e) {
            // 이 대상은 이전 실행에서 이미 끝났다(결과 기록 전에 프로세스가 죽은 경우). 다시 돌리지 않는다.
            status = JobStatus.SUCCEEDED;
            errorCode = "ALREADY_COMPLETE";
        } catch (Exception e) {
            // 금융 payload나 키가 섞일 수 있어 예외 종류만 남긴다.
            log.error("Batch task failed. taskId={} type={}", task.taskId(), e.getClass().getName());
            status = JobStatus.FAILED;
            errorCode = "BATCH_ERROR";
        } finally {
            running.clear(task.taskId());
        }
        queue.complete(task.taskId(), workerId, task.attemptNo(), status, counts, errorCode, clock.instant());
        if (task.type() == JobType.PRICE_SYNC && !queue.hasUnfinishedTasks(task.requestId())) {
            leases.release(LeaseStore.PRICE_SYNC, leaseOwner);
        }
        return true;
    }

    private JobExecution start(Job job, JobParameters parameters) throws Exception {
        try {
            return jobOperator.start(job, parameters);
        } catch (JobExecutionAlreadyRunningException e) {
            // 죽은 프로세스가 STARTED로 남긴 실행. 메타데이터를 직접 고치지 않고 recover로 정리한 뒤 재시작한다.
            JobExecution abandoned = jobRepository.getLastJobExecution(job.getName(), parameters);
            if (abandoned == null) {
                throw e;
            }
            jobOperator.recover(abandoned);
            return jobOperator.start(job, parameters);
        }
    }

    /** identifying 파라미터는 불변 taskId 하나뿐이다. 금융값·대상 목록은 넣지 않는다. */
    private static JobParameters parameters(ClaimedTask task) {
        return new JobParametersBuilder()
                .addString("taskId", task.taskId().toString(), true)
                .addString("jobType", task.type().name(), false)
                .addString("dryRun", Boolean.toString(task.dryRun()), false)
                .toJobParameters();
    }
}
