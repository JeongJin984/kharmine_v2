-- 자산 슬롯: 계좌+종목 또는 계좌+현금통화 (DB 4장). 소유자 일치는 복합 FK로 강제한다 (DB 7장).
CREATE TABLE asset_slot (
    id BINARY(16) NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    account_id BINARY(16) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    instrument_id BINARY(16) NULL,
    cash_currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_asset_slot PRIMARY KEY (id),
    CONSTRAINT uq_asset_slot_owner UNIQUE (id, owner_user_id),
    CONSTRAINT fk_asset_slot_account_owner FOREIGN KEY (account_id, owner_user_id)
        REFERENCES asset_account (id, owner_user_id),
    CONSTRAINT fk_asset_slot_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT ck_asset_slot_kind CHECK (kind IN ('SECURITY', 'CASH')),
    CONSTRAINT ck_asset_slot_target CHECK (
        (kind = 'SECURITY' AND instrument_id IS NOT NULL AND cash_currency IS NULL)
        OR (kind = 'CASH' AND cash_currency IS NOT NULL AND instrument_id IS NULL)),
    CONSTRAINT uq_asset_slot_account_instrument UNIQUE (account_id, instrument_id),
    CONSTRAINT uq_asset_slot_account_currency UNIQUE (account_id, cash_currency),
    INDEX ix_asset_slot_account_kind (account_id, kind)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
