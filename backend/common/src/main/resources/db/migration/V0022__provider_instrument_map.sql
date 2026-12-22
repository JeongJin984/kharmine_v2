-- 제공자 종목코드 ↔ 내부 종목 (DB 4장).
CREATE TABLE provider_instrument_map (
    provider_id BINARY(16) NOT NULL,
    provider_instrument_id VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    instrument_id BINARY(16) NOT NULL,
    valid_from DATE NOT NULL,
    valid_to DATE NULL,
    CONSTRAINT uq_provider_instrument_map UNIQUE (provider_id, provider_instrument_id, valid_from),
    CONSTRAINT fk_provider_instrument_map_provider FOREIGN KEY (provider_id) REFERENCES market_data_provider (id),
    CONSTRAINT fk_provider_instrument_map_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    INDEX ix_provider_instrument_map_instrument (instrument_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
