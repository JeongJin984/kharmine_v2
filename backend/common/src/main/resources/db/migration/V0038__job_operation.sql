-- 운영자의 재시작·중지·취소 기록 (DB 9.1, admin A6).
CREATE TABLE job_operation (
    id BINARY(16) NOT NULL,
    job_request_id BINARY(16) NOT NULL,
    operation VARCHAR(32) NOT NULL,
    actor_user_id BINARY(16) NOT NULL,
    reason TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_job_operation PRIMARY KEY (id),
    CONSTRAINT fk_job_operation_request FOREIGN KEY (job_request_id) REFERENCES job_request (id),
    CONSTRAINT fk_job_operation_actor FOREIGN KEY (actor_user_id) REFERENCES app_user (id),
    CONSTRAINT ck_job_operation_kind CHECK (operation IN ('RESTART', 'STOP', 'CANCEL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
