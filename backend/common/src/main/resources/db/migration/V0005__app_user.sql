-- 사용자 계정 (DB 2장). id는 UUIDv7을 BINARY(16)으로 저장한다 (ADR 0008).
CREATE TABLE app_user (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    email VARCHAR(255) NULL,
    email_normalized VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    password_hash VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    nickname_normalized VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    account_status VARCHAR(32) NOT NULL,
    community_restricted_until DATETIME(6) NULL,
    authorization_version INT NOT NULL DEFAULT 0,
    last_login_at DATETIME(6) NULL,
    CONSTRAINT pk_app_user PRIMARY KEY (id),
    CONSTRAINT uq_app_user_email_normalized UNIQUE (email_normalized),
    CONSTRAINT uq_app_user_nickname_normalized UNIQUE (nickname_normalized),
    CONSTRAINT ck_app_user_account_status CHECK (account_status IN
        ('PENDING_VERIFICATION', 'ACTIVE', 'SUSPENDED', 'WITHDRAWAL_PENDING', 'WITHDRAWN')),
    CONSTRAINT ck_app_user_credentials CHECK (account_status = 'WITHDRAWN'
        OR (email IS NOT NULL AND email_normalized IS NOT NULL AND password_hash IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
