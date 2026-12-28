-- 업무 잠금 (DB 9.1). 재획득마다 fencing_token이 커진다. Spring Batch 실행 상태와는 별개다.
CREATE TABLE resource_lease (
    resource_type VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    resource_id BINARY(16) NOT NULL,
    owner_token VARCHAR(255) NULL,
    lease_until DATETIME(6) NULL,
    fencing_token BIGINT NOT NULL,
    CONSTRAINT pk_resource_lease PRIMARY KEY (resource_type, resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
