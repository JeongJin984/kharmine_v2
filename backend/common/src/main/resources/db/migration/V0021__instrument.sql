-- 종목 카탈로그 (DB 4장). 상장 단위(MIC + 코드). 활성 상장만 고유하도록 생성 컬럼 + UNIQUE를 쓴다.
CREATE TABLE instrument (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    venue_mic VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    symbol VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    asset_type VARCHAR(255) NOT NULL,
    name VARCHAR(255) NOT NULL,
    isin VARCHAR(255) NULL,
    fractional_allowed BOOLEAN NOT NULL,
    valid_from DATE NOT NULL,
    valid_to DATE NULL,
    active_listing_key VARCHAR(511) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin AS (IF(valid_to IS NULL, CONCAT(venue_mic, ':', symbol), NULL)) STORED,
    CONSTRAINT pk_instrument PRIMARY KEY (id),
    CONSTRAINT uq_instrument_active_listing UNIQUE (active_listing_key),
    INDEX ix_instrument_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
