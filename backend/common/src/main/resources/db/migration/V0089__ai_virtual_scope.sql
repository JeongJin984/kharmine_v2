-- 마지막으로 AI가 저장한 추가 리포트 초안인지 (SPEC 11.1, ADR 0032). 사람이 저장하거나 발행하면 풀린다.
ALTER TABLE portfolio_report_draft
    ADD COLUMN ai_written BOOLEAN NOT NULL DEFAULT FALSE AFTER body_markdown;

-- 실물 계좌의 자산이 담긴 적이 있으면 참이고 다시 거짓이 되지 않는다. AI에게는 이 포트폴리오가 없는 것과 같다 (INV-23).
-- 계좌를 지우면 배정 이력도 지워지므로 이력으로 다시 계산하지 않고 표시를 남긴다.
ALTER TABLE portfolio
    ADD COLUMN held_real_assets BOOLEAN NOT NULL DEFAULT FALSE AFTER state_generation;

UPDATE portfolio p
SET p.held_real_assets = TRUE
WHERE EXISTS (
    SELECT 1
    FROM portfolio_allocation a
    JOIN asset_slot s ON s.id = a.asset_slot_id
    JOIN asset_account c ON c.id = s.account_id
    WHERE a.portfolio_id = p.id AND c.kind = 'REAL');
