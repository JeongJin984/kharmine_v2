-- 어드민 사용자 목록의 "마지막 입력 시각"이 그 사용자의 거래를 전부 읽지 않게 한다 (docs/query-plans.md).
-- 앞 컬럼이 같으므로 기존 소유자 인덱스를 대신한다.
ALTER TABLE ledger_entry
    ADD INDEX ix_ledger_entry_owner_updated (owner_user_id, updated_at),
    DROP INDEX ix_ledger_entry_owner;
