-- 종목별 일별 시세 (M9 수익률 그래프, ADR 0041). 거래일은 그 시장의 날짜다. 장이 끝난 날만 넣고, 다시 받으면 덮어쓴다.
-- 시가·고가·저가는 캔들용이고 제공자가 주지 않으면 비운다.
CREATE TABLE daily_close (
    instrument_id BINARY(16) NOT NULL,
    trade_date DATE NOT NULL,
    open_price DECIMAL(28,10) NULL,
    high_price DECIMAL(28,10) NULL,
    low_price DECIMAL(28,10) NULL,
    close_price DECIMAL(28,10) NOT NULL,
    currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    provider_id BINARY(16) NOT NULL,
    price_source VARCHAR(32) NOT NULL,
    fetched_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_daily_close PRIMARY KEY (instrument_id, trade_date),
    CONSTRAINT fk_daily_close_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT fk_daily_close_provider FOREIGN KEY (provider_id) REFERENCES market_data_provider (id),
    CONSTRAINT ck_daily_close_source CHECK (price_source IN ('MOCK', 'LIVE')),
    CONSTRAINT ck_daily_close_price CHECK (close_price > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
