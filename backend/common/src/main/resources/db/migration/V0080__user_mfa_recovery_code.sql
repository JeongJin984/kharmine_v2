-- 휴대폰을 잃었을 때 쓰는 일회용 복구 코드. 해시만 저장한다 (ADR 0018).
CREATE TABLE user_mfa_recovery_code (
    user_id BINARY(16) NOT NULL,
    code_hash VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    used_at DATETIME(6) NULL,
    CONSTRAINT pk_user_mfa_recovery_code PRIMARY KEY (user_id, code_hash),
    CONSTRAINT fk_user_mfa_recovery_code_mfa FOREIGN KEY (user_id) REFERENCES user_mfa (user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
