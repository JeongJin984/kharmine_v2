-- 성능 측정용 대표 데이터 (ARCH 7장): 사용자 100, 계좌 500, 거래 100만, 종목 2,000 + 글·리포트·감사 로그.
-- 비어 있거나 버려도 되는 격리 스택에만 넣는다. scripts/dev/perf/run.sh가 실행한다.
-- 원장과 보유(holding_current)가 맞도록 만든다: 계좌마다 입금 1건 + 매수 1,999건(종목 20개, 1주씩).
SET SESSION foreign_key_checks = 0, unique_checks = 0, cte_max_recursion_depth = 100000, time_zone = '+00:00';
SET @now = UTC_TIMESTAMP(6);
SET @provider = (SELECT id FROM market_data_provider WHERE code = 'MOCK');
SET @hash = (SELECT password_hash FROM app_user WHERE email_normalized = 'ops@example.com');

CREATE TEMPORARY TABLE num (n INT PRIMARY KEY);
INSERT INTO num WITH RECURSIVE s(n) AS (SELECT 0 UNION ALL SELECT n + 1 FROM s WHERE n < 49999) SELECT n FROM s;
CREATE TEMPORARY TABLE acc (a INT PRIMARY KEY);
INSERT INTO acc SELECT n FROM num WHERE n < 500;
CREATE TEMPORARY TABLE k20 (k INT PRIMARY KEY);
INSERT INTO k20 SELECT n FROM num WHERE n < 20;

-- 식별자: 018f0000-<종류>-7000-8000-<순번>
INSERT INTO app_user (id, created_at, updated_at, version, email, email_normalized, password_hash, nickname_normalized, account_status)
SELECT UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n), 12, '0'))), @now, @now, 0, CONCAT('perf-', n, '@example.com'),
       CONCAT('perf-', n, '@example.com'), @hash, CONCAT('perf', n), 'ACTIVE' FROM num WHERE n < 100;
INSERT INTO public_profile (id, created_at, updated_at, version, user_id, nickname, visibility_status)
SELECT UNHEX(CONCAT('018f0000a00270008000', LPAD(HEX(n), 12, '0'))), @now, @now, 0,
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n), 12, '0'))), CONCAT('perf', n), 'VISIBLE' FROM num WHERE n < 100;
INSERT INTO user_group_member (group_id, user_id, created_at)
SELECT UUID_TO_BIN('018f0000-0000-7000-8000-000000000201'), UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n), 12, '0'))), @now
FROM num WHERE n < 100;

-- 종목은 Mock이 가격을 아는 세 코드에 나눠 연결한다. 유효 시작일을 달리해 유일 제약을 지킨다.
INSERT INTO instrument (id, created_at, updated_at, venue_mic, symbol, currency, asset_type, name, fractional_allowed, valid_from)
SELECT UNHEX(CONCAT('018f0000a00370008000', LPAD(HEX(n), 12, '0'))), @now, @now, 'XKRX', CONCAT('P', LPAD(n, 5, '0')), 'KRW',
       'STOCK', CONCAT('부하종목 ', n), FALSE, '2015-01-01' FROM num WHERE n < 2000;
INSERT INTO provider_instrument_map (provider_id, provider_instrument_id, instrument_id, valid_from)
SELECT @provider, ELT(1 + n MOD 3, 'MOCK:XKRX:KHX', 'MOCK:XKRX:KHY', 'MOCK:XKRX:KHZ'),
       UNHEX(CONCAT('018f0000a00370008000', LPAD(HEX(n), 12, '0'))), DATE_ADD('2015-01-01', INTERVAL n DIV 3 DAY)
FROM num WHERE n < 2000;
INSERT INTO price_snapshot (id, instrument_id, price, currency, price_type, as_of, provider_id, price_source, fetched_at)
SELECT UNHEX(CONCAT('018f0000a00470008000', LPAD(HEX(n), 12, '0'))), UNHEX(CONCAT('018f0000a00370008000', LPAD(HEX(n), 12, '0'))),
       50000, 'KRW', 'LAST', @now - INTERVAL 1 HOUR, @provider, 'MOCK', @now - INTERVAL 1 HOUR FROM num WHERE n < 2000;
INSERT INTO price_current (instrument_id, price_snapshot_id, generation, last_fetched_at, last_success_at)
SELECT instrument_id, id, 1, fetched_at, fetched_at FROM price_snapshot WHERE HEX(id) LIKE '018F0000A004%';

INSERT INTO asset_account (id, created_at, updated_at, version, owner_user_id, name, institution_label, status, ledger_generation)
SELECT UNHEX(CONCAT('018f0000a00570008000', LPAD(HEX(a), 12, '0'))), @now, @now, 0,
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(a DIV 5), 12, '0'))), CONCAT('계좌 ', a MOD 5), CONCAT('기관 ', a MOD 5),
       'ACTIVE', 2000 FROM acc;
INSERT INTO asset_slot (id, owner_user_id, account_id, kind, instrument_id, cash_currency, created_at)
SELECT UNHEX(CONCAT('018f0000a00670008000', LPAD(HEX(a * 32 + k), 12, '0'))),
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(a DIV 5), 12, '0'))), UNHEX(CONCAT('018f0000a00570008000', LPAD(HEX(a), 12, '0'))),
       'SECURITY', UNHEX(CONCAT('018f0000a00370008000', LPAD(HEX((a * 4 + k) MOD 2000), 12, '0'))), NULL, @now FROM acc JOIN k20;
INSERT INTO holding_current (asset_slot_id, quantity, average_cost, ledger_generation, last_entry_date)
SELECT UNHEX(CONCAT('018f0000a00670008000', LPAD(HEX(a * 32 + k), 12, '0'))), IF(k = 0, 99, 100), 50000, 2000,
       DATE_ADD('2017-01-01', INTERVAL IF(k = 0, 1980, 1980 + k) DAY) FROM acc JOIN k20;
INSERT INTO asset_slot (id, owner_user_id, account_id, kind, instrument_id, cash_currency, created_at)
SELECT UNHEX(CONCAT('018f0000a00670008000', LPAD(HEX(a * 32 + 31), 12, '0'))),
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(a DIV 5), 12, '0'))), UNHEX(CONCAT('018f0000a00570008000', LPAD(HEX(a), 12, '0'))),
       'CASH', NULL, 'KRW', @now FROM acc;
INSERT INTO holding_current (asset_slot_id, quantity, average_cost, ledger_generation, last_entry_date)
SELECT UNHEX(CONCAT('018f0000a00670008000', LPAD(HEX(a * 32 + 31), 12, '0'))), 100000000, NULL, 2000, '2017-01-01' FROM acc;

INSERT INTO ledger_entry (id, created_at, updated_at, version, owner_user_id, account_id, current_revision_id, deleted)
SELECT UNHEX(CONCAT('018f0000a00770008000', LPAD(HEX(a * 2000 + n), 12, '0'))),
       '2024-01-01' + INTERVAL (a * 2000 + n) SECOND, '2024-01-01' + INTERVAL (a * 2000 + n) SECOND, 0,
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(a DIV 5), 12, '0'))), UNHEX(CONCAT('018f0000a00570008000', LPAD(HEX(a), 12, '0'))),
       UNHEX(CONCAT('018f0000a00870008000', LPAD(HEX(a * 2000 + n), 12, '0'))), FALSE
FROM acc STRAIGHT_JOIN num WHERE n < 2000;
INSERT INTO ledger_entry_revision (id, entry_id, revision_no, entry_type, trade_date, instrument_id, currency, quantity,
    unit_price, fee_amount, tax_amount, cash_amount, affects_cash, created_by, created_at)
SELECT UNHEX(CONCAT('018f0000a00870008000', LPAD(HEX(a * 2000 + n), 12, '0'))),
       UNHEX(CONCAT('018f0000a00770008000', LPAD(HEX(a * 2000 + n), 12, '0'))), 1, IF(n = 0, 'CASH_IN', 'BUY'),
       DATE_ADD('2017-01-01', INTERVAL n DAY),
       IF(n = 0, NULL, UNHEX(CONCAT('018f0000a00370008000', LPAD(HEX((a * 4 + n MOD 20) MOD 2000), 12, '0')))), 'KRW',
       IF(n = 0, NULL, 1), IF(n = 0, NULL, 50000), IF(n = 0, NULL, 0), IF(n = 0, NULL, 0), IF(n = 0, 100000000, NULL), n = 0,
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(a DIV 5), 12, '0'))), '2024-01-01' + INTERVAL (a * 2000 + n) SECOND
FROM acc STRAIGHT_JOIN num WHERE n < 2000;

-- 사용자마다 포트폴리오 1개. 계좌 5개의 슬롯 105개를 모두 배정한다.
INSERT INTO portfolio (id, created_at, updated_at, version, owner_user_id, name, base_currency, status, state_generation)
SELECT UNHEX(CONCAT('018f0000a00970008000', LPAD(HEX(n), 12, '0'))), @now, @now, 0,
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n), 12, '0'))), '부하 포트폴리오', 'KRW', 'DRAFT', 1 FROM num WHERE n < 100;
INSERT INTO portfolio_plan_draft (portfolio_id, targets_json, version, updated_at)
SELECT id, JSON_ARRAY(), 0, @now FROM portfolio WHERE HEX(id) LIKE '018F0000A009%';
INSERT INTO portfolio_allocation (id, created_at, updated_at, version, owner_user_id, portfolio_id, asset_slot_id, valid_from)
SELECT UNHEX(CONCAT('018f0000a00a', SUBSTR(HEX(s.id), 13))), @now, @now, 0, s.owner_user_id,
       UNHEX(CONCAT('018F0000A0097000', SUBSTR(HEX(s.owner_user_id), 17))), s.id, @now
FROM asset_slot s WHERE HEX(s.id) LIKE '018F0000A006%';

-- 리포트 10,000개(포트폴리오당 100개, 본문 객체는 없음: 목록만 잰다), 글 20,000개, 감사 로그 50,000건.
INSERT INTO report_tag (id, owner_user_id, display_name, normalized_name, created_at, updated_at, version)
SELECT UNHEX(CONCAT('018f0000a00b70008000', LPAD(HEX(a), 12, '0'))), UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(a DIV 5), 12, '0'))),
       CONCAT('tag', a MOD 5), CONCAT('tag', a MOD 5), @now, @now, 0 FROM acc;
INSERT INTO portfolio_report (id, created_at, updated_at, version, portfolio_id, owner_user_id, status, latest_revision_no,
    latest_title, latest_summary, latest_published_at, sort_title, has_unpublished_draft)
SELECT UNHEX(CONCAT('018f0000a00c70008000', LPAD(HEX(n), 12, '0'))), @now, @now - INTERVAL n SECOND, 0,
       UNHEX(CONCAT('018f0000a00970008000', LPAD(HEX(n DIV 100), 12, '0'))), UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n DIV 100), 12, '0'))),
       'ACTIVE', 1, CONCAT('리포트 ', n), '요약', @now - INTERVAL n SECOND, CONCAT('리포트 ', n), FALSE FROM num WHERE n < 10000;
INSERT INTO portfolio_report_tag (report_id, tag_id, owner_user_id)
SELECT UNHEX(CONCAT('018f0000a00c70008000', LPAD(HEX(n), 12, '0'))),
       UNHEX(CONCAT('018f0000a00b70008000', LPAD(HEX((n DIV 100) * 5 + n MOD 5), 12, '0'))),
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n DIV 100), 12, '0'))) FROM num WHERE n < 10000;
INSERT INTO community_post (id, created_at, updated_at, version, author_user_id, public_profile_id, instrument_id, title, body_markdown, status)
SELECT UNHEX(CONCAT('018f0000a00d70008000', LPAD(HEX(n), 12, '0'))), @now - INTERVAL n MINUTE, @now - INTERVAL n MINUTE, 0,
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n MOD 100), 12, '0'))), UNHEX(CONCAT('018f0000a00270008000', LPAD(HEX(n MOD 100), 12, '0'))),
       IF(n MOD 2 = 0, NULL, UNHEX(CONCAT('018f0000a00370008000', LPAD(HEX(n MOD 2000), 12, '0')))),
       CONCAT('부하 글 ', n), REPEAT('본문 내용입니다. ', 40), 'VISIBLE' FROM num WHERE n < 20000;
INSERT INTO community_post_tag (post_id, normalized_name, display_name, position)
SELECT UNHEX(CONCAT('018f0000a00d70008000', LPAD(HEX(n), 12, '0'))), CONCAT('태그', n MOD 200), CONCAT('태그', n MOD 200), 0 FROM num WHERE n < 20000;
INSERT INTO audit_log (id, occurred_at, actor_type, actor_user_id, action, target_type, target_id, outcome)
SELECT UNHEX(CONCAT('018f0000a00e70008000', LPAD(HEX(n), 12, '0'))), @now - INTERVAL n MINUTE, 'USER',
       UNHEX(CONCAT('018f0000a00170008000', LPAD(HEX(n MOD 100), 12, '0'))), 'PERF_SEED', 'NONE', NULL, 'SUCCESS' FROM num WHERE n < 50000;

ANALYZE TABLE app_user, asset_account, asset_slot, holding_current, ledger_entry, ledger_entry_revision, instrument,
    provider_instrument_map, price_snapshot, price_current, portfolio, portfolio_allocation, portfolio_report,
    portfolio_report_tag, community_post, community_post_tag, audit_log;
SELECT (SELECT COUNT(*) FROM ledger_entry) AS entries, (SELECT COUNT(*) FROM asset_account) AS accounts,
       (SELECT COUNT(*) FROM instrument) AS instruments;
