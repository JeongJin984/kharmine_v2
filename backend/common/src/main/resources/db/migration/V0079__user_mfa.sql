-- 운영자 2단계 인증(TOTP). 비밀은 앱이 암호화한 값만 저장한다 (ADR 0018).
CREATE TABLE user_mfa (
    user_id BINARY(16) NOT NULL,
    secret_ciphertext VARBINARY(255) NOT NULL,
    last_used_step BIGINT NOT NULL,
    enrolled_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_user_mfa PRIMARY KEY (user_id),
    CONSTRAINT fk_user_mfa_user FOREIGN KEY (user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
