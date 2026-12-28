-- 업무 작업 큐: 대상 단위 (DB 9.1). id(UUID 문자열)가 Spring Batch identifying 파라미터 taskId다.
CREATE TABLE job_task (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    job_request_id BINARY(16) NOT NULL,
    target_type VARCHAR(32) NOT NULL,
    target_id BINARY(16) NULL,
    target_key VARCHAR(255) NULL,
    status VARCHAR(32) NOT NULL,
    fixed_parameters JSON NULL,
    claimed_by VARCHAR(255) NULL,
    claimed_until DATETIME(6) NULL,
    CONSTRAINT pk_job_task PRIMARY KEY (id),
    CONSTRAINT fk_job_task_request FOREIGN KEY (job_request_id) REFERENCES job_request (id),
    CONSTRAINT ck_job_task_target CHECK (target_type IN ('INSTRUMENT_BATCH', 'PORTFOLIO', 'USER', 'SYSTEM')),
    CONSTRAINT ck_job_task_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'PARTIAL_FAILED', 'FAILED',
        'STOPPED', 'CANCELLED', 'RECOVERY_REQUIRED')),
    INDEX ix_job_task_claim (status, claimed_until, created_at),
    INDEX ix_job_task_request (job_request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
