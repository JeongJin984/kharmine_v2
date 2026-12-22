-- 스케줄 회차 (DB 9.1). 같은 회차는 한 번만 등록된다(중복 기동 방지).
CREATE TABLE job_schedule_firing (
    schedule_id BINARY(16) NOT NULL,
    scheduled_for DATETIME(6) NOT NULL,
    config_version INT NOT NULL,
    job_request_id BINARY(16) NOT NULL,
    CONSTRAINT uq_job_schedule_firing UNIQUE (schedule_id, scheduled_for),
    CONSTRAINT fk_job_schedule_firing_schedule FOREIGN KEY (schedule_id) REFERENCES job_schedule (id),
    CONSTRAINT fk_job_schedule_firing_request FOREIGN KEY (job_request_id) REFERENCES job_request (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
