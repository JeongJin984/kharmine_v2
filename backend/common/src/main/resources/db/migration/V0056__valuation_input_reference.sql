-- 스냅샷이 쓴 입력 (DB 6장). 같은 입력이면 같은 결과가 나와야 한다(재현). 계좌 삭제 시 그 계좌의 참조 행은 지운다.
CREATE TABLE valuation_input_reference (
    snapshot_id BINARY(16) NOT NULL,
    reference_type VARCHAR(32) NOT NULL,
    reference_id BINARY(16) NOT NULL,
    source_as_of DATETIME(6) NULL,
    generation BIGINT NULL,
    CONSTRAINT fk_input_reference_snapshot FOREIGN KEY (snapshot_id) REFERENCES portfolio_snapshot (id),
    CONSTRAINT ck_input_reference_type CHECK (reference_type IN
        ('ALLOCATION', 'ACCOUNT', 'ASSET_SLOT', 'PRICE_SNAPSHOT', 'FX_SNAPSHOT', 'PLAN_VERSION')),
    INDEX ix_input_reference_snapshot (snapshot_id),
    INDEX ix_input_reference_target (reference_type, reference_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
