-- 통화별 최신 환율 포인터 (DB 4장). price_current와 같은 규칙.
CREATE TABLE fx_current (
    quote_currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    fx_snapshot_id BINARY(16) NULL,
    generation BIGINT NOT NULL,
    last_fetched_at DATETIME(6) NULL,
    last_success_at DATETIME(6) NULL,
    last_failure_at DATETIME(6) NULL,
    CONSTRAINT pk_fx_current PRIMARY KEY (quote_currency),
    CONSTRAINT fk_fx_current_snapshot FOREIGN KEY (fx_snapshot_id) REFERENCES fx_snapshot (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
