-- 주요 목록 쿼리의 실행 계획 (DB 11장). 대표 데이터(seed.sql)를 넣은 격리 스택에서 돌린다. 저장소 코드의 SQL과 같은 모양이다.
SET @u = UUID_TO_BIN('018f0000-a001-7000-8000-000000000007');
SET @a = UUID_TO_BIN('018f0000-a005-7000-8000-000000000023');
SET @i = UUID_TO_BIN('018f0000-a003-7000-8000-000000000001');
SET @p = UUID_TO_BIN('018f0000-a009-7000-8000-000000000007');
SET @t = UUID_TO_BIN('018f0000-a00b-7000-8000-000000000024');
SELECT 'Q1 거래 목록(전체 계좌, 첫 쪽)' AS q;
EXPLAIN ANALYZE SELECT e.id, r.trade_date FROM ledger_entry e JOIN ledger_entry_revision r ON r.id = e.current_revision_id
 WHERE e.owner_user_id = @u AND e.deleted = FALSE ORDER BY r.trade_date DESC, e.created_at DESC, e.id DESC LIMIT 21;
SELECT 'Q2 거래 목록(계좌 하나)' AS q;
EXPLAIN ANALYZE SELECT e.id, r.trade_date FROM ledger_entry e JOIN ledger_entry_revision r ON r.id = e.current_revision_id
 WHERE e.owner_user_id = @u AND e.deleted = FALSE AND e.account_id = @a ORDER BY r.trade_date DESC, e.created_at DESC, e.id DESC LIMIT 21;
SELECT 'Q3 보유(소유자 전체)' AS q;
EXPLAIN ANALYZE SELECT s.id, h.quantity, i.symbol FROM asset_slot s JOIN holding_current h ON h.asset_slot_id = s.id
 LEFT JOIN instrument i ON i.id = s.instrument_id WHERE s.owner_user_id = @u ORDER BY s.account_id, s.kind DESC, i.symbol, s.cash_currency;
SELECT 'Q4 시세 갱신 대상 종목' AS q;
EXPLAIN ANALYZE SELECT DISTINCT s.instrument_id FROM asset_slot s JOIN asset_account a ON a.id = s.account_id AND a.status = 'ACTIVE'
 JOIN holding_current h ON h.asset_slot_id = s.id AND h.quantity <> 0 LEFT JOIN instrument i ON i.id = s.instrument_id
 WHERE s.kind = 'SECURITY' AND s.owner_user_id = @u;
SELECT 'Q5 커뮤니티 피드(전체)' AS q;
EXPLAIN ANALYZE SELECT p.id FROM community_post p WHERE p.status = 'VISIBLE'
 AND p.author_user_id NOT IN (SELECT b.blocked_user_id FROM user_block b WHERE b.blocker_user_id = @u) ORDER BY p.created_at DESC, p.id DESC LIMIT 21;
SELECT 'Q6 종목을 단 글' AS q;
EXPLAIN ANALYZE SELECT p.id FROM community_post p WHERE p.status = 'VISIBLE'
 AND p.author_user_id NOT IN (SELECT b.blocked_user_id FROM user_block b WHERE b.blocker_user_id = @u) AND p.instrument_id = @i ORDER BY p.created_at DESC, p.id DESC LIMIT 21;
SELECT 'Q7 글 검색(맞는 글이 거의 없을 때)' AS q;
EXPLAIN ANALYZE SELECT p.id FROM community_post p WHERE p.status = 'VISIBLE'
 AND (p.title LIKE '%글 19999%' OR p.body_markdown LIKE '%글 19999%') ORDER BY p.created_at DESC, p.id DESC LIMIT 21;
SELECT 'Q8 리포트 목록(소유자, 최신순)' AS q;
EXPLAIN ANALYZE SELECT r.id FROM portfolio_report r WHERE r.owner_user_id = @u AND r.status = 'ACTIVE' ORDER BY r.published_sort_at DESC, r.id DESC LIMIT 21;
SELECT 'Q9 리포트 목록(태그 모두 포함)' AS q;
EXPLAIN ANALYZE SELECT r.id FROM portfolio_report r WHERE r.owner_user_id = @u AND r.status = 'ACTIVE' AND r.id IN (SELECT l.report_id FROM portfolio_report_tag l
 WHERE l.owner_user_id = @u AND l.tag_id IN (@t) GROUP BY l.report_id HAVING COUNT(*) = 1) ORDER BY r.published_sort_at DESC, r.id DESC LIMIT 21;
SELECT 'Q10 감사 로그' AS q;
EXPLAIN ANALYZE SELECT l.id FROM audit_log l LEFT JOIN public_profile p ON p.user_id = l.actor_user_id ORDER BY l.occurred_at DESC, l.id DESC LIMIT 51;
SELECT 'Q11 어드민 사용자 목록' AS q;
EXPLAIN ANALYZE SELECT u.id, (SELECT COUNT(*) FROM asset_account a WHERE a.owner_user_id = u.id) AS c,
 (SELECT MAX(e.updated_at) FROM ledger_entry e WHERE e.owner_user_id = u.id) AS m
 FROM app_user u JOIN public_profile p ON p.user_id = u.id ORDER BY u.created_at DESC, u.id DESC LIMIT 51 OFFSET 0;
SELECT 'Q12 작업 큐 후보' AS q;
EXPLAIN ANALYZE SELECT t.id FROM job_task t JOIN job_request r ON r.id = t.job_request_id WHERE r.execution_mode IN ('LIGHTWEIGHT') AND r.status IN ('QUEUED', 'RUNNING')
 AND (t.status = 'QUEUED' OR (t.status = 'RUNNING' AND t.claimed_until < UTC_TIMESTAMP(6))) ORDER BY r.priority, t.created_at, t.id LIMIT 20;
