package com.kharmine.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.testsupport.KharmineMySql;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Spring Batch 6의 기본 저장소는 메타데이터를 남기지 않으므로, JDBC JobRepository가 실제로
 * {@code BATCH_*}에 행을 쌓는지 확인한다 (ARCH 12.1). 여기의 작업은 테스트 전용이다.
 */
@SpringBootTest(properties = "kharmine.worker.loops-enabled=false")
class BatchJdbcJobRepositoryIT {

    private static final String JOB_NAME = "bootstrapCheckJob";
    private static final AtomicInteger RUNS = new AtomicInteger();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @TestConfiguration
    static class TestJobConfiguration {

        @Bean
        Job bootstrapCheckJob(JobRepository jobRepository) {
            return new JobBuilder(JOB_NAME, jobRepository)
                    .start(new StepBuilder("bootstrapCheckStep", jobRepository)
                            .tasklet((contribution, chunkContext) -> {
                                RUNS.incrementAndGet();
                                return RepeatStatus.FINISHED;
                            })
                            .build())
                    .build();
        }
    }

    @Autowired
    JobOperator jobOperator;

    @Autowired
    Job bootstrapCheckJob;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void jobRunsOnlyWhenStartedAndIsRecordedInBatchTables() throws Exception {
        // spring.batch.job.enabled=false: 컨텍스트가 떠도 작업은 돌지 않는다.
        assertThat(RUNS.get()).isZero();
        assertThat(instanceCount()).isZero();

        String taskId = UUID.randomUUID().toString();
        JobParameters parameters = new JobParametersBuilder()
                .addString("taskId", taskId, true)
                .addString("jobType", "HOUSEKEEPING", false)
                .addString("dryRun", "false", false)
                .toJobParameters();

        JobExecution execution = jobOperator.start(bootstrapCheckJob, parameters);

        assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(RUNS.get()).isEqualTo(1);
        assertThat(instanceCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM BATCH_STEP_EXECUTION WHERE JOB_EXECUTION_ID = ? AND STATUS = 'COMPLETED'",
                        Integer.class,
                        execution.getId()))
                .isEqualTo(1);
        // identifying 파라미터는 taskId 하나뿐이다.
        assertThat(jdbc.queryForList(
                        "SELECT PARAMETER_NAME FROM BATCH_JOB_EXECUTION_PARAMS WHERE JOB_EXECUTION_ID = ? AND IDENTIFYING = 'Y'",
                        String.class,
                        execution.getId()))
                .containsExactly("taskId");

        // 같은 taskId는 같은 JobInstance다. 끝난 인스턴스는 다시 돌지 않는다.
        assertThatThrownBy(() -> jobOperator.start(bootstrapCheckJob, parameters))
                .isInstanceOf(JobInstanceAlreadyCompleteException.class);
        assertThat(RUNS.get()).isEqualTo(1);
        assertThat(instanceCount()).isEqualTo(1);
    }

    private Integer instanceCount() {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM BATCH_JOB_INSTANCE WHERE JOB_NAME = ?", Integer.class, JOB_NAME);
    }
}
