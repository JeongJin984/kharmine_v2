-- 시세 설정 변경 이력 (DB 9.1). 불변.
CREATE TABLE market_data_setting_revision (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    price_cache_ttl_seconds INT NOT NULL,
    refresh_button_cooldown_seconds INT NOT NULL,
    actor_user_id BINARY(16) NULL,
    reason TEXT NULL,
    CONSTRAINT pk_market_data_setting_revision PRIMARY KEY (id),
    CONSTRAINT uq_market_data_setting_revision UNIQUE (version),
    CONSTRAINT fk_market_data_setting_revision_actor FOREIGN KEY (actor_user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
