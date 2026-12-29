-- 추가 리포트 공개 여부 (SPEC 8장, ADR 0029). 이미 쓴 리포트는 모두 비공개로 남는다.
ALTER TABLE portfolio_report
    ADD COLUMN visibility VARCHAR(32) NOT NULL DEFAULT 'PRIVATE' AFTER status,
    ADD CONSTRAINT ck_portfolio_report_visibility CHECK (visibility IN ('PRIVATE', 'PUBLIC')),
    ADD INDEX ix_report_shared_published (visibility, status, published_sort_at DESC, id DESC);
