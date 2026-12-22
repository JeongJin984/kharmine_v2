-- 스케줄 (DB 9.1). 임의 cron이 아니라 하루 1회 실행 시각(local_run_time)만 둔다.
CREATE TABLE job_schedule (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    name VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    job_type VARCHAR(32) NOT NULL,
    enabled BOOLEAN NOT NULL,
    local_run_time TIME NOT NULL,
    timezone VARCHAR(255) NOT NULL,
    parameter_defaults JSON NULL,
    activated_at DATETIME(6) NOT NULL,
    last_planned_at DATETIME(6) NULL,
    config_version INT NOT NULL,
    CONSTRAINT pk_job_schedule PRIMARY KEY (id),
    CONSTRAINT uq_job_schedule_name UNIQUE (name),
    CONSTRAINT ck_job_schedule_type CHECK (job_type IN ('PRICE_SYNC', 'INSTRUMENT_SYNC', 'REPORT_STORAGE_GC', 'HOUSEKEEPING'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
