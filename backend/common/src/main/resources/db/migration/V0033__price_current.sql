-- 종목별 최신 가격 포인터 (DB 4장). 더 새로운 기준시각의 결과로만 전진한다 (INV-10).
CREATE TABLE price_current (
    instrument_id BINARY(16) NOT NULL,
    price_snapshot_id BINARY(16) NULL,
    generation BIGINT NOT NULL,
    last_fetched_at DATETIME(6) NULL,
    last_success_at DATETIME(6) NULL,
    last_failure_at DATETIME(6) NULL,
    CONSTRAINT pk_price_current PRIMARY KEY (instrument_id),
    CONSTRAINT fk_price_current_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT fk_price_current_snapshot FOREIGN KEY (price_snapshot_id) REFERENCES price_snapshot (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
