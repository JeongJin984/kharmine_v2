-- 포트폴리오가 이 자산을 담은 평균 단가 (SPEC 7·9장, ADR 0024). 현금이거나 단가를 모르면 NULL.
-- 이미 배정된 자산은 지금 자산의 평균 단가로 시작한다.
ALTER TABLE portfolio_allocation
    ADD COLUMN average_cost DECIMAL(28,10) NULL AFTER quantity,
    ADD CONSTRAINT ck_allocation_average_cost CHECK (average_cost IS NULL OR average_cost >= 0);

UPDATE portfolio_allocation a
    JOIN holding_current h ON h.asset_slot_id = a.asset_slot_id
SET a.average_cost = h.average_cost
WHERE a.valid_to IS NULL;
