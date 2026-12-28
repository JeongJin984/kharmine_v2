-- 계획 버전의 목표 비중 (DB 6장). 불변. 항목 키는 SECURITY:{종목 UUID} 또는 CASH:{통화} (SPEC 8장).
CREATE TABLE portfolio_target (
    plan_version_id BINARY(16) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    instrument_id BINARY(16) NULL,
    cash_currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL,
    target_weight_pct DECIMAL(9,6) NOT NULL,
    tolerance_pp DECIMAL(9,6) NOT NULL,
    target_key VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin AS (IF(kind = 'SECURITY', CONCAT('SECURITY:', BIN_TO_UUID(instrument_id)),
        CONCAT('CASH:', cash_currency))) STORED NOT NULL,
    CONSTRAINT pk_portfolio_target PRIMARY KEY (plan_version_id, target_key),
    CONSTRAINT fk_portfolio_target_plan FOREIGN KEY (plan_version_id) REFERENCES portfolio_plan_version (id),
    CONSTRAINT fk_portfolio_target_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT ck_portfolio_target_kind CHECK (kind IN ('SECURITY', 'CASH')),
    CONSTRAINT ck_portfolio_target_shape CHECK (
        (kind = 'SECURITY' AND instrument_id IS NOT NULL AND cash_currency IS NULL)
        OR (kind = 'CASH' AND cash_currency IS NOT NULL AND instrument_id IS NULL)),
    CONSTRAINT ck_portfolio_target_weight CHECK (target_weight_pct BETWEEN 0 AND 100),
    CONSTRAINT ck_portfolio_target_tolerance CHECK (tolerance_pp BETWEEN 0 AND 100)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
