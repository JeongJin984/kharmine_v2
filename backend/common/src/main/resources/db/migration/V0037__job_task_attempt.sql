-- 실행 시도 (DB 9.1). SPRING_BATCH면 BATCH_JOB_EXECUTION을 가리키지만 FK는 걸지 않는다(메타데이터 정리와 독립).
CREATE TABLE job_task_attempt (
    id BINARY(16) NOT NULL,
    task_id BINARY(16) NOT NULL,
    attempt_no INT NOT NULL,
    batch_job_execution_id BIGINT NULL,
    counts JSON NULL,
    error_code VARCHAR(255) NULL,
    started_at DATETIME(6) NOT NULL,
    ended_at DATETIME(6) NULL,
    CONSTRAINT pk_job_task_attempt PRIMARY KEY (id),
    CONSTRAINT fk_job_task_attempt_task FOREIGN KEY (task_id) REFERENCES job_task (id),
    CONSTRAINT uq_job_task_attempt_no UNIQUE (task_id, attempt_no),
    CONSTRAINT uq_job_task_attempt_execution UNIQUE (batch_job_execution_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
