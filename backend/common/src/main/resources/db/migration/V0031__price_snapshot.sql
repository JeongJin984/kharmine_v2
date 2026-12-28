-- 가격 스냅샷 (DB 4장). 불변. 제공자 응답 원문은 저장하지 않는다.
CREATE TABLE price_snapshot (
    id BINARY(16) NOT NULL,
    instrument_id BINARY(16) NOT NULL,
    price DECIMAL(28,10) NOT NULL,
    currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    price_type VARCHAR(32) NOT NULL,
    as_of DATETIME(6) NOT NULL,
    provider_id BINARY(16) NOT NULL,
    price_source VARCHAR(32) NOT NULL,
    fetched_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_price_snapshot PRIMARY KEY (id),
    CONSTRAINT fk_price_snapshot_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT fk_price_snapshot_provider FOREIGN KEY (provider_id) REFERENCES market_data_provider (id),
    CONSTRAINT ck_price_snapshot_type CHECK (price_type IN ('LAST', 'CLOSE')),
    CONSTRAINT ck_price_snapshot_source CHECK (price_source IN ('MOCK', 'LIVE')),
    INDEX ix_price_snapshot_instrument_asof (instrument_id, as_of DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
