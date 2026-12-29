-- 운영자가 공개 리포트를 숨긴다 (admin SPEC A5, ADR 0029). 작성자의 공개 여부와 따로 두어, 작성자가 다시 공개해도 풀리지 않는다.
ALTER TABLE portfolio_report
    ADD COLUMN hidden_by_operator BOOLEAN NOT NULL DEFAULT FALSE AFTER visibility;
