-- 탈퇴 요청 (DB 10장). 탈퇴 요청 트랜잭션에서 ACCOUNT_DELETION 작업과 함께 저장한다. 사용자당 한 번뿐이다.
-- job_request_id는 작업 기록 보관 기간(180일)이 지나면 NULL이 된다.
CREATE TABLE account_deletion_request (
    id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    status VARCHAR(32) NOT NULL,
    policy_version VARCHAR(255) NOT NULL,
    requested_at DATETIME(6) NOT NULL,
    processed_at DATETIME(6) NULL,
    sanitized_error TEXT NULL,
    job_request_id BINARY(16) NULL,
    CONSTRAINT pk_account_deletion_request PRIMARY KEY (id),
    CONSTRAINT uq_account_deletion_request_user UNIQUE (user_id),
    CONSTRAINT fk_account_deletion_request_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_account_deletion_request_job FOREIGN KEY (job_request_id) REFERENCES job_request (id),
    CONSTRAINT ck_account_deletion_request_status CHECK (status IN ('REQUESTED', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_account_deletion_request_processed CHECK ((status = 'COMPLETED') = (processed_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
