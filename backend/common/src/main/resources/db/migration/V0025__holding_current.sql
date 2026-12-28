-- 원장 합계의 캐시 (DB 4장, INV-09). 원장과 같은 트랜잭션에서 갱신한다.
CREATE TABLE holding_current (
    asset_slot_id BINARY(16) NOT NULL,
    quantity DECIMAL(28,10) NOT NULL,
    average_cost DECIMAL(28,10) NULL,
    ledger_generation BIGINT NOT NULL,
    last_entry_date DATE NULL,
    CONSTRAINT pk_holding_current PRIMARY KEY (asset_slot_id),
    CONSTRAINT fk_holding_current_slot FOREIGN KEY (asset_slot_id) REFERENCES asset_slot (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
