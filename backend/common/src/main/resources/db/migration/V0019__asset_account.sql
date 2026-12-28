-- 기록용 계좌 (DB 4장). 실제 증권계좌와 연결되지 않는다. 계좌번호 컬럼은 없다.
CREATE TABLE asset_account (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    name VARCHAR(40) NOT NULL,
    institution_label VARCHAR(60) NULL,
    memo VARCHAR(200) NULL,
    trade_affects_cash_default BOOLEAN NOT NULL DEFAULT TRUE,
    status VARCHAR(32) NOT NULL,
    ledger_generation BIGINT NOT NULL,
    CONSTRAINT pk_asset_account PRIMARY KEY (id),
    CONSTRAINT uq_asset_account_owner UNIQUE (id, owner_user_id),
    CONSTRAINT fk_asset_account_owner FOREIGN KEY (owner_user_id) REFERENCES app_user (id),
    CONSTRAINT ck_asset_account_status CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    INDEX ix_asset_account_owner_status (owner_user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
