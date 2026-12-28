-- 포트폴리오 (DB 6장). 계좌와 독립적인 목적별 묶음. 기준 통화는 KRW 고정.
CREATE TABLE portfolio (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    name VARCHAR(60) NOT NULL,
    description VARCHAR(500) NULL,
    base_currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    status VARCHAR(32) NOT NULL,
    current_plan_version_id BINARY(16) NULL,
    current_snapshot_id BINARY(16) NULL,
    state_generation BIGINT NOT NULL,
    CONSTRAINT pk_portfolio PRIMARY KEY (id),
    CONSTRAINT uq_portfolio_owner UNIQUE (id, owner_user_id),
    CONSTRAINT fk_portfolio_owner FOREIGN KEY (owner_user_id) REFERENCES app_user (id),
    CONSTRAINT ck_portfolio_name CHECK (CHAR_LENGTH(name) BETWEEN 1 AND 60),
    CONSTRAINT ck_portfolio_description CHECK (description IS NULL OR CHAR_LENGTH(description) <= 500),
    CONSTRAINT ck_portfolio_currency CHECK (base_currency = 'KRW'),
    CONSTRAINT ck_portfolio_status CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED')),
    INDEX ix_portfolio_owner_list (owner_user_id, status, created_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
