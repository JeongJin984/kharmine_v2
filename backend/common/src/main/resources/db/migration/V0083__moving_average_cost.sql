-- 자산의 평균 단가를 이동평균으로 다시 계산한다 (ADR 0025). 계산 규칙은 LedgerMath.foldSecurity와 같다:
-- 날짜순(같은 날은 입력순)으로, 살 때 남은 수량과 섞고, 팔 때는 그대로 두고, 다 팔면 비운다.
SET SESSION cte_max_recursion_depth = 1000000;

CREATE TEMPORARY TABLE moving_average_cost AS
WITH RECURSIVE line AS (
    SELECT s.id AS slot_id,
           r.entry_type IN ('OPENING_POSITION', 'BUY') AS acquires,
           IF(r.entry_type = 'SELL', -r.quantity, r.quantity) AS delta,
           r.unit_price,
           ROW_NUMBER() OVER (PARTITION BY s.id ORDER BY r.trade_date, e.created_at, e.id) AS n
    FROM asset_slot s
        JOIN ledger_entry e ON e.account_id = s.account_id AND e.deleted = FALSE
        JOIN ledger_entry_revision r ON r.id = e.current_revision_id AND r.instrument_id = s.instrument_id
    WHERE s.kind = 'SECURITY' AND r.quantity IS NOT NULL
      AND r.entry_type IN ('OPENING_POSITION', 'BUY', 'SELL', 'ADJUSTMENT')
), fold AS (
    SELECT slot_id, n, CAST(delta AS DECIMAL(38, 10)) AS held,
           CAST(IF(acquires, unit_price, NULL) AS DECIMAL(28, 10)) AS cost
    FROM line
    WHERE n = 1
    UNION ALL
    SELECT line.slot_id, line.n, CAST(fold.held + line.delta AS DECIMAL(38, 10)),
           CAST(CASE
                    WHEN fold.held + line.delta <= 0 THEN NULL
                    WHEN NOT line.acquires THEN fold.cost
                    WHEN fold.held <= 0 THEN line.unit_price
                    ELSE (fold.held * fold.cost + line.delta * line.unit_price) / (fold.held + line.delta)
                END AS DECIMAL(28, 10))
    FROM fold JOIN line ON line.slot_id = fold.slot_id AND line.n = fold.n + 1
)
SELECT fold.slot_id AS asset_slot_id, fold.cost AS average_cost
FROM fold JOIN (SELECT slot_id, MAX(n) AS n FROM line GROUP BY slot_id) last_line USING (slot_id, n);

-- 자산의 평균 단가를 그대로 담고 있던 배정은 새 평균 단가를 따라간다. 따로 산 단가가 섞인 배정은 그대로 둔다.
UPDATE portfolio_allocation a
    JOIN holding_current h ON h.asset_slot_id = a.asset_slot_id AND h.average_cost <=> a.average_cost
    JOIN moving_average_cost m ON m.asset_slot_id = a.asset_slot_id
SET a.average_cost = m.average_cost
WHERE a.valid_to IS NULL;

UPDATE holding_current h JOIN moving_average_cost m ON m.asset_slot_id = h.asset_slot_id
SET h.average_cost = m.average_cost;

DROP TEMPORARY TABLE moving_average_cost;
