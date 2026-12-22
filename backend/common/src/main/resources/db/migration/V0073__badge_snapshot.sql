-- 라벨 계산 결과 (DB 8장). 비중·금액·수량은 저장하지 않는다. 응답할 때 만료·동의·계정 상태를 다시 검사한다.
CREATE TABLE badge_snapshot (
    id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    instrument_id BINARY(16) NOT NULL,
    badge_code VARCHAR(32) NOT NULL,
    calculated_at DATETIME(6) NOT NULL,
    valid_until DATETIME(6) NOT NULL,
    consent_version INT NOT NULL,
    ledger_generation BIGINT NOT NULL,
    price_source VARCHAR(32) NULL,
    CONSTRAINT pk_badge_snapshot PRIMARY KEY (id),
    CONSTRAINT uq_badge_snapshot UNIQUE (user_id, instrument_id, badge_code),
    CONSTRAINT fk_badge_snapshot_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_badge_snapshot_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT ck_badge_snapshot_code CHECK (badge_code IN ('HOLDING_DECLARED', 'HIGH_WEIGHT_DECLARED')),
    CONSTRAINT ck_badge_snapshot_source CHECK (price_source IS NULL OR price_source IN ('MOCK', 'LIVE', 'MIXED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
