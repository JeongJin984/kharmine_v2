-- 운영자 계정 (ADR 0039). 관리자 페이지에만 로그인한다. 서비스 회원(app_user)과 테이블·로그인·세션이 모두 따로다.
-- 같은 이메일이 app_user에 있어도 상관없다(서로 다른 계정이다).
-- password_hash가 NULL이면 비밀번호를 아직 정하지 않았거나(PENDING_VERIFICATION) 기록용으로만 남은 계정이다.
CREATE TABLE operator_account (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    email VARCHAR(255) NOT NULL,
    email_normalized VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    password_hash VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    name VARCHAR(60) NOT NULL,
    account_status VARCHAR(32) NOT NULL,
    authorization_version INT NOT NULL DEFAULT 0,
    last_login_at DATETIME(6) NULL,
    CONSTRAINT pk_operator_account PRIMARY KEY (id),
    CONSTRAINT uq_operator_account_email_normalized UNIQUE (email_normalized),
    CONSTRAINT ck_operator_account_status CHECK (account_status IN ('PENDING_VERIFICATION', 'ACTIVE', 'SUSPENDED')),
    CONSTRAINT ck_operator_account_active_password CHECK (account_status <> 'ACTIVE' OR password_hash IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
