-- 환율 스냅샷 (DB 4장). 불변. 방향은 1 quote = rate KRW로 고정한다.
CREATE TABLE fx_snapshot (
    id BINARY(16) NOT NULL,
    quote_currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    base_currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    rate DECIMAL(28,12) NOT NULL,
    as_of DATETIME(6) NOT NULL,
    provider_id BINARY(16) NOT NULL,
    price_source VARCHAR(32) NOT NULL,
    fetched_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_fx_snapshot PRIMARY KEY (id),
    CONSTRAINT fk_fx_snapshot_provider FOREIGN KEY (provider_id) REFERENCES market_data_provider (id),
    CONSTRAINT ck_fx_snapshot_base CHECK (base_currency = 'KRW'),
    CONSTRAINT ck_fx_snapshot_source CHECK (price_source IN ('MOCK', 'LIVE')),
    INDEX ix_fx_snapshot_quote_asof (quote_currency, as_of DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
