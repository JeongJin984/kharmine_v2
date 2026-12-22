-- 화면 시세 캐시·갱신 버튼 간격 (DB 9.1). 행 1개.
CREATE TABLE market_data_setting (
    singleton_key VARCHAR(16) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    price_cache_ttl_seconds INT NOT NULL DEFAULT 60,
    refresh_button_cooldown_seconds INT NOT NULL DEFAULT 30,
    updated_by BINARY(16) NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    CONSTRAINT pk_market_data_setting PRIMARY KEY (singleton_key),
    CONSTRAINT ck_market_data_setting_singleton CHECK (singleton_key = 'GLOBAL'),
    CONSTRAINT ck_market_data_setting_ttl CHECK (price_cache_ttl_seconds BETWEEN 30 AND 600),
    CONSTRAINT ck_market_data_setting_cooldown CHECK (refresh_button_cooldown_seconds BETWEEN 10 AND 300),
    CONSTRAINT fk_market_data_setting_updater FOREIGN KEY (updated_by) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
