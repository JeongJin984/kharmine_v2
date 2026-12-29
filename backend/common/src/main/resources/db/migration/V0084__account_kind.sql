-- 계좌 구분 (SPEC 6·7장, ADR 0027): REAL은 증권사에서 불러온 실물 계좌, VIRTUAL는 사용자가 직접 만든 가상 계좌.
ALTER TABLE asset_account
    ADD COLUMN kind VARCHAR(32) NOT NULL DEFAULT 'VIRTUAL' AFTER status,
    ADD CONSTRAINT ck_asset_account_kind CHECK (kind IN ('REAL', 'VIRTUAL'));

-- 전에 불러온 계좌는 첫 거래의 메모로 알아본다(불러오기가 남기는 문구).
UPDATE asset_account a
SET a.kind = 'REAL'
WHERE EXISTS (
    SELECT 1 FROM ledger_entry e JOIN ledger_entry_revision r ON r.entry_id = e.id
    WHERE e.account_id = a.id AND r.revision_no = 1 AND r.note = '계좌 불러오기'
      AND r.entry_type IN ('OPENING_POSITION', 'CASH_IN'));
