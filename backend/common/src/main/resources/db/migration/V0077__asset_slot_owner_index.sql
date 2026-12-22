-- 소유자 전체 보유 조회(자산 화면, 시세 갱신 대상 고르기)가 모든 사용자의 슬롯을 훑지 않게 한다 (docs/query-plans.md).
CREATE INDEX ix_asset_slot_owner_kind ON asset_slot (owner_user_id, kind);
