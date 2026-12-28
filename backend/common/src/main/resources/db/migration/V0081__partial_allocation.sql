-- 자산을 여러 포트폴리오에 나눠 배정한다 (SPEC 7장, ADR 0022).
-- quantity가 NULL이면 전량(슬롯당 하나), 값이 있으면 그 수량·금액만큼이다. 기존 배정은 모두 전량이다.
-- 합계가 보유를 넘지 않는 것과 전량·일부를 섞지 않는 것은 계좌 행을 잠근 애플리케이션이 지킨다.
ALTER TABLE portfolio_allocation
    ADD COLUMN quantity DECIMAL(28,10) NULL AFTER asset_slot_id,
    ADD COLUMN whole_slot_id BINARY(16) AS (IF(valid_to IS NULL AND quantity IS NULL, asset_slot_id, NULL)) STORED,
    ADD CONSTRAINT ck_allocation_quantity CHECK (quantity IS NULL OR quantity > 0),
    DROP INDEX uq_asset_slot_active_allocation,
    ADD CONSTRAINT uq_allocation_active_slot_portfolio UNIQUE (active_slot_id, portfolio_id),
    ADD CONSTRAINT uq_allocation_whole_slot UNIQUE (whole_slot_id);
