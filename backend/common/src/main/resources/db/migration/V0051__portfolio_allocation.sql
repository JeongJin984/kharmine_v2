-- 배정 (DB 6·7장). 슬롯당 활성 배정은 하나뿐이다(INV-03): 생성 컬럼 + UNIQUE.
-- 포트폴리오·슬롯의 소유자가 같아야 한다: 복합 FK.
CREATE TABLE portfolio_allocation (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    portfolio_id BINARY(16) NOT NULL,
    asset_slot_id BINARY(16) NOT NULL,
    valid_from DATETIME(6) NOT NULL,
    valid_to DATETIME(6) NULL,
    active_slot_id BINARY(16) AS (IF(valid_to IS NULL, asset_slot_id, NULL)) STORED,
    CONSTRAINT pk_portfolio_allocation PRIMARY KEY (id),
    CONSTRAINT fk_allocation_portfolio_owner FOREIGN KEY (portfolio_id, owner_user_id)
        REFERENCES portfolio (id, owner_user_id),
    CONSTRAINT fk_allocation_slot_owner FOREIGN KEY (asset_slot_id, owner_user_id)
        REFERENCES asset_slot (id, owner_user_id),
    CONSTRAINT ck_allocation_interval CHECK (valid_to IS NULL OR valid_to >= valid_from),
    CONSTRAINT uq_asset_slot_active_allocation UNIQUE (active_slot_id),
    INDEX ix_allocation_portfolio (portfolio_id, valid_from, valid_to)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
