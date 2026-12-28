-- 스케줄 변경 이력 (DB 9.1). 불변.
CREATE TABLE job_schedule_revision (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    schedule_id BINARY(16) NOT NULL,
    config_version INT NOT NULL,
    enabled BOOLEAN NOT NULL,
    local_run_time TIME NOT NULL,
    timezone VARCHAR(255) NOT NULL,
    parameter_defaults JSON NULL,
    actor_user_id BINARY(16) NULL,
    reason TEXT NULL,
    CONSTRAINT pk_job_schedule_revision PRIMARY KEY (id),
    CONSTRAINT fk_job_schedule_revision_schedule FOREIGN KEY (schedule_id) REFERENCES job_schedule (id),
    CONSTRAINT fk_job_schedule_revision_actor FOREIGN KEY (actor_user_id) REFERENCES app_user (id),
    CONSTRAINT uq_job_schedule_revision UNIQUE (schedule_id, config_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
