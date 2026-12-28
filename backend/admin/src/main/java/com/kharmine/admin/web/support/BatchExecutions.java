package com.kharmine.admin.web.support;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.stereotype.Component;

/**
 * 실행 기록 상세의 Spring Batch 쪽 정보. 단계별 결과·건수는 {@code BATCH_*}를 직접 SQL로 읽지 않고 JobRepository로
 * 읽는다(admin ARCH 1장). admin은 실행 ID로 읽기만 하고 Job을 시작·변경하지 않는다.
 */
@Component
public class BatchExecutions {

    /** 실행 한 건의 요약. 시각은 JVM 시간대(UTC, DB 9.2)의 LocalDateTime 그대로다. */
    public record ExecutionView(
            long executionId, long instanceId, String status, String exitCode, LocalDateTime start, LocalDateTime end,
            List<StepView> steps) {
    }

    public record StepView(
            String name, String status, long readCount, long writeCount, long skipCount, long commitCount,
            String exitCode) {
    }

    private final JobRepository jobRepository;

    BatchExecutions(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    public Optional<ExecutionView> execution(Long executionId) {
        if (executionId == null) {
            return Optional.empty();
        }
        JobExecution execution = jobRepository.getJobExecution(executionId);
        if (execution == null) {
            return Optional.empty();
        }
        List<StepView> steps = execution.getStepExecutions().stream()
                .map(BatchExecutions::step)
                .toList();
        return Optional.of(new ExecutionView(
                execution.getId(), execution.getJobInstance().getId(), execution.getStatus().name(),
                // 종료 설명(스택 추적 등)은 화면에 내지 않는다. 종료 코드만.
                execution.getExitStatus().getExitCode(), execution.getStartTime(), execution.getEndTime(), steps));
    }

    private static StepView step(StepExecution step) {
        return new StepView(
                step.getStepName(), step.getStatus().name(), step.getReadCount(), step.getWriteCount(),
                step.getSkipCount(), step.getCommitCount(), step.getExitStatus().getExitCode());
    }
}
