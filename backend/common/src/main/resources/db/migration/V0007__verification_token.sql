-- 이메일 확인·비밀번호 재설정 토큰 (DB 2장). 원문은 저장하지 않고 해시만 둔다.
CREATE TABLE verification_token (
    id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    purpose VARCHAR(32) NOT NULL,
    token_hash VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_verification_token PRIMARY KEY (id),
    CONSTRAINT uq_verification_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_verification_token_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT ck_verification_token_purpose CHECK (purpose IN ('EMAIL_VERIFICATION', 'PASSWORD_RESET'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
