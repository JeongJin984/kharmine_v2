-- 평가 스냅샷의 항목 (DB 6장). 항목 키는 목표와 같은 형식이다.
CREATE TABLE portfolio_snapshot_item (
    snapshot_id BINARY(16) NOT NULL,
    target_key VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    value_krw DECIMAL(28,10) NULL,
    target_weight_pct DECIMAL(9,6) NULL,
    current_weight_pct DECIMAL(9,6) NULL,
    drift_pp DECIMAL(9,6) NULL,
    drift_state VARCHAR(32) NOT NULL,
    CONSTRAINT uq_snapshot_item UNIQUE (snapshot_id, target_key),
    CONSTRAINT fk_snapshot_item_snapshot FOREIGN KEY (snapshot_id) REFERENCES portfolio_snapshot (id),
    CONSTRAINT ck_snapshot_item_state CHECK (drift_state IN ('IN_BAND', 'OUT_OF_BAND', 'UNVERIFIED', 'NOT_CALCULABLE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
