# Kharmine 코어 DB 테이블 명세서

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 DB 공통 규약과 코어 테이블을 다룬다. 권한·감사 테이블은 `../admin/KHARMINE_DB.md`이며 이 문서 1장 공통 규약을 따른다.
> 이 문서는 **최소 논리 모델**이다. 컬럼 타입은 권장값이며, 테이블을 합치거나 빼면 ADR에 근거를 남긴다. **MySQL 9.7 LTS(InnoDB) 기준**(jay 결정 2026-12-21), 마이그레이션은 Flyway.

---

## 1. 공통 규약

- 이름은 snake_case. PK는 UUID를 `BINARY(16)`로 저장(`UUID_TO_BIN(uuid, 1)`로 시간순 정렬, API에는 문자열 UUID). Spring Batch·Spring Session 내부 테이블은 각 프레임워크의 공식 스키마를 버전 관리된 마이그레이션에 포함한다.
- **공통 컬럼**(표에 `공통`으로 표시): 변경 가능한 엔티티는 `id BINARY(16) PK`, `created_at DATETIME(6) NOT NULL`, `updated_at DATETIME(6) NOT NULL`, `version integer NOT NULL`(낙관적 잠금). 불변 리비전·스냅샷은 `id`, `created_at`만 두고 내용을 UPDATE하지 않는다.
- 타입: 금액·수량·가격 `DECIMAL(28,10)`, 환율 `DECIMAL(28,12)`, 비중·이탈폭 `DECIMAL(9,6)`, 시각 `DATETIME(6)`에 **UTC로 저장**(`TIMESTAMP`는 2038년 한계로 쓰지 않음), 날짜 `DATE`, JSON은 `JSON`. `FLOAT`·`DOUBLE` 금지.
- 문자열: 코드·식별자·해시·이메일처럼 인덱스 대상은 `VARCHAR(n)`(Enum은 `VARCHAR(32)`), 본문은 `TEXT`, Markdown 50,000자 필드는 `MEDIUMTEXT`.
- 문자셋 `utf8mb4`. 기본 콜레이션 `utf8mb4_0900_ai_ci`, 정규화 값·해시·토큰·코드처럼 정확히 비교해야 하는 컬럼은 `utf8mb4_bin`.
- 연결 설정: 세션 시간대 `+00:00`, JDBC `connectionTimeZone=UTC`, `sql_mode`에 `STRICT_TRANS_TABLES` 포함. 엔진은 InnoDB.
- Enum은 `VARCHAR(32)` + `CHECK` 제약(MySQL 8.0.16+에서 강제됨. MySQL `ENUM` 타입·숫자 ordinal 금지). 표의 값 목록이 CHECK 대상이다.
- 소유권은 `owner_user_id`로 두고, 소유자 일치는 복합 FK로 DB에서 강제한다(7장).
- 운영 스키마 자동 변경 금지(`ddl-auto=validate`). 마이그레이션 계정과 런타임 계정을 분리한다.
- **MySQL 주의:** 부분 인덱스가 없으므로 "조건부 고유"는 생성 컬럼(STORED) + UNIQUE로 만든다. MySQL DDL은 트랜잭션으로 롤백되지 않으므로 Flyway 마이그레이션은 한 파일에 DDL 하나씩 작게 나눈다. 기본 격리 수준 REPEATABLE READ의 갭 락을 고려해 큐 claim은 `SELECT … FOR UPDATE SKIP LOCKED`로 짧게 처리한다.
- MySQL 예약어(`key`, `trigger`, `order`, `rank` 등)는 컬럼 이름으로 쓰지 않는다.
- 범례: `PK` 기본키, `FK→t` 외래키, `U` 고유, `NN` NOT NULL, `CK` CHECK, `IX` 인덱스.

## 2. 인증·계정

### app_user
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | id·created_at·updated_at·version |
| email | VARCHAR(255) | NULL | 입력값(앞뒤 공백 제거). 탈퇴 완료 시 NULL |
| email_normalized | VARCHAR(255) | U, NULL | 비교용 정규화 값. 탈퇴 완료(WITHDRAWN) 시 NULL로 비워 관리자가 같은 이메일로 새 계정을 만들 수 있다 |
| password_hash | VARCHAR(255) | NULL | Argon2id 해시. 응답·로그 금지. 탈퇴 완료 시 NULL. 비밀번호를 정하기 전에는 누구도 모르는 무작위 값의 해시가 들어 있다 |
| | | CK(account_status = 'WITHDRAWN' OR (email IS NOT NULL AND email_normalized IS NOT NULL AND password_hash IS NOT NULL)) | MySQL UNIQUE는 NULL 여러 개를 허용 |
| nickname_normalized | VARCHAR(255) | U, NN | 비교용 정규화 닉네임 |
| account_status | VARCHAR(32) | NN, CK | PENDING_VERIFICATION(관리자가 만들었고 비밀번호를 아직 정하지 않음. 이름만 예전 그대로) / ACTIVE / SUSPENDED / WITHDRAWAL_PENDING / WITHDRAWN |
| community_restricted_until | DATETIME(6) | | 커뮤니티 쓰기 제한 종료 시각 |
| authorization_version | integer | NN, 기본 0 | 권한 변경 시 증가(어드민 문서 A1) |
| last_login_at | DATETIME(6) | | |

### public_profile
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| user_id | BINARY(16) | U, NN, FK→app_user | 1:1 |
| nickname | VARCHAR(255) | NN | 표시용 닉네임(2~20자) |
| visibility_status | VARCHAR(32) | NN, CK | 공개 상태 |

### verification_token
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | |
| user_id | BINARY(16) | NN, FK→app_user | |
| purpose | VARCHAR(32) | NN, CK | PASSWORD_RESET(24시간). 관리자가 발급하는 비밀번호 설정 링크다. EMAIL_VERIFICATION은 V0090에서 행을 지우고 CK에서 뺐다(ADR 0036) |
| token_hash | VARCHAR(255) | U, NN | 토큰 원문은 저장하지 않음 |
| expires_at | DATETIME(6) | NN | |
| consumed_at | DATETIME(6) | | 일회용 |
| created_at | DATETIME(6) | NN | |

### user_session_activity
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| management_id | BINARY(16) | PK | 화면·API용 세션 관리 ID(세션 ID 원문 대신) |
| framework_session_ref | VARCHAR(255) | U, NN | Spring Session 행 참조 |
| user_id | BINARY(16) | NN, FK→app_user | |
| authenticated_at | DATETIME(6) | NN | |
| last_seen_at | DATETIME(6) | NN | 분당 최대 1회 갱신 |
| absolute_expires_at | DATETIME(6) | NN | 절대 만료(기본 12시간) |
| masked_ip | VARCHAR(255) | | 마스킹 IP |
| user_agent_summary | VARCHAR(255) | | UA 요약 |

Spring Session JDBC 테이블(`SPRING_SESSION`, `SPRING_SESSION_ATTRIBUTES`)은 공식 MySQL 스키마(`schema-mysql.sql`)를 그대로 쓴다. 서비스와 관리자 페이지가 이 테이블을 같이 쓰지만 쿠키 이름과 세션 주체 종류가 달라 서로의 세션을 쓸 수 없다. 운영자 세션 관리 정보는 `operator_session_activity`(어드민 DB 1장, ADR 0039)에 따로 둔다.

### ai_access_key (AI 연결 키, V0088, ADR 0031)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | |
| user_id | BINARY(16) | NN, FK→app_user | 탈퇴하거나 링크로 비밀번호를 다시 정할 때 행을 지운다 |
| name | VARCHAR(40) | NN, CK(1~40자) | 사용자가 붙인 이름 |
| key_hash | CHAR(64) | U, NN | SHA-256. 원문은 저장하지 않는다 |
| key_hint | VARCHAR(4) | NN | 원문의 끝 4자. 목록에서 구분용 |
| created_at / expires_at | DATETIME(6) | NN | 만료는 만든 뒤 90일 |
| last_used_at | DATETIME(6) | NULL | 분당 최대 1회 갱신 |

## 3. 권한 → `../admin/KHARMINE_DB.md` 1장

운영자 계정(`operator_account`)과 그 그룹 소속·비밀번호 토큰·세션·2단계 인증 테이블도 어드민 DB 1장에 있다(ADR 0039). 이 장(2장)의 `app_user`·`verification_token`·`user_session_activity`는 서비스 회원 계정만 담는다.

## 4. 계좌·종목·시세

계좌·보유·거래는 사용자가 직접 입력하거나 불러온 잔고를 확인하고 저장한다(CORE 6·6.1). 불러오기용 테이블은 없고, 증권사 키를 담는 컬럼을 만들지 않는다(INV-21). 서비스가 스스로 외부에서 받는 것은 시세·종목 마스터·환율뿐이다(CORE 13).

### asset_account
사용자가 만드는 기록용 계좌. 실제 증권계좌와 연결되지 않는다.

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| owner_user_id | BINARY(16) | NN, FK→app_user | |
| name | VARCHAR(40) | NN | 1~40자 |
| institution_label | VARCHAR(60) | | 기관명 자유 입력(예: LS증권 위탁) |
| memo | VARCHAR(200) | | 계좌번호 입력 금지 안내 |
| trade_affects_cash_default | boolean | NN, 기본 true | 매수·매도 시 현금 반영 기본값 |
| status | VARCHAR(32) | NN, CK | ACTIVE / ARCHIVED |
| kind | VARCHAR(32) | NN, CK, 기본 VIRTUAL | REAL(증권사에서 불러옴) / VIRTUAL(직접 만듦). 바뀌지 않음(ADR 0027). 포트폴리오의 구분은 활성 배정의 이 값으로 구한다 |
| ledger_generation | bigint | NN | 원장 변경마다 증가(평가·라벨 비교용) |
| | | U(id, owner_user_id), IX(owner_user_id, status) | |

### market_data_provider
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | |
| code | VARCHAR(32) | U, NN | `MOCK`, `LS_SEC` 등 |
| mode | VARCHAR(32) | NN, CK | MOCK / LIVE |
| capabilities | JSON | NN | 지원 시장·환율 여부·호출 한도 |
| active | boolean | NN | 동시에 1개만 사용(설정으로 선택) |

시세 키는 이 테이블에 두지 않는다(서버 비밀 설정, ARCH 8).

### instrument / provider_instrument_map
| 테이블 | 컬럼 | 제약 | 설명 |
|---|---|---|---|
| instrument | id BINARY(16), created_at, updated_at, venue_mic VARCHAR(255), symbol VARCHAR(255), currency char(3), asset_type VARCHAR(255), name VARCHAR(255), isin VARCHAR(255) NULL, fractional_allowed boolean, valid_from date, valid_to date NULL | 생성 컬럼 active_listing_key=`IF(valid_to IS NULL, CONCAT(venue_mic,':',symbol), NULL)` + U | 상장 단위 종목. KRX는 MIC `XKRX`. 종목 마스터 동기화로 채움 |
| provider_instrument_map | provider_id BINARY(16) FK→market_data_provider, provider_instrument_id VARCHAR(255), instrument_id BINARY(16), valid_from date, valid_to date NULL | U(provider_id, provider_instrument_id, valid_from) | 제공자 종목코드 매핑. 모호하면 격리(아래 instrument_mapping_issue) |

### instrument_mapping_issue (격리·수동 매핑, 어드민 A10)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| provider_id | BINARY(16) | NN, FK→market_data_provider | |
| issue_type | VARCHAR(32) | NN, CK | UNMAPPED_INSTRUMENT(내부 종목에 제공자 코드 없음) / UNKNOWN_PROVIDER_CODE(제공자 코드에 내부 종목 없음) / AMBIGUOUS(후보 여럿) |
| instrument_id | BINARY(16) | FK→instrument | |
| provider_instrument_id | VARCHAR(255) | | |
| candidates | JSON | | 후보 제공자 코드·종목 요약(이름 유사도 자동 연결 금지) |
| status | VARCHAR(32) | NN, CK | OPEN / MAPPED / UNSUPPORTED(이 제공자에서 지원 안 함, 평가에서 그 슬롯을 뺌, CORE 9) |
| resolved_by | BINARY(16) | FK→app_user | V0096 이전 기록의 수동 처리자(그때의 회원 계정). 새 기록은 NULL |
| resolved_by_operator_id | BINARY(16) | FK→operator_account | 수동 처리한 운영자(V0096, ADR 0039) |
| resolved_at | DATETIME(6) | | |
| | | IX(provider_id, status), 생성 컬럼 open_key=`IF(status='OPEN', CONCAT(issue_type,':',IFNULL(HEX(instrument_id),''),':',IFNULL(provider_instrument_id,'')), NULL)` + U(provider_id, open_key) | 같은 문제의 OPEN 행 1개. 처리 사유는 감사 로그 |

### asset_slot
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | 불변 |
| owner_user_id | BINARY(16) | NN | U(id, owner_user_id) — 복합 FK 대상 |
| account_id | BINARY(16) | NN, FK→asset_account | 계좌 소유자와 일치(복합 FK) |
| kind | VARCHAR(32) | NN, CK | SECURITY / CASH |
| instrument_id | BINARY(16) | FK→instrument | SECURITY면 NN |
| cash_currency | char(3) | | CASH면 NN |
| created_at | DATETIME(6) | NN | 해당 종목·통화 첫 거래 입력 시 생성 |
| | | CK(kind별 null 규칙), U(account_id, instrument_id), U(account_id, cash_currency), IX(account_id, kind), IX(owner_user_id, kind) | 소유자 전체 보유 조회용 |

### holding_current (파생)
원장 합계의 캐시. 원장과 같은 트랜잭션에서 갱신하고, 불일치하면 원장으로 다시 만든다(INV-09).

| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| asset_slot_id | BINARY(16) | PK, FK→asset_slot | |
| quantity | DECIMAL(28,10) | NN | SECURITY 수량 또는 CASH 금액 |
| average_cost | DECIMAL(28,10) | | 입력이 있을 때만 |
| ledger_generation | bigint | NN | |
| last_entry_date | date | | 마지막 입력 거래일 |

### price_snapshot / fx_snapshot (불변)
| 테이블 | 컬럼 | 제약 |
|---|---|---|
| price_snapshot | id BINARY(16), instrument_id BINARY(16) FK, price DECIMAL(28,10), currency char(3), price_type VARCHAR(32) CK(LAST/CLOSE), as_of DATETIME(6), provider_id BINARY(16) FK, price_source VARCHAR(32) CK(MOCK/LIVE), fetched_at DATETIME(6) | IX(instrument_id, as_of DESC, id DESC) |
| fx_snapshot | id BINARY(16), quote_currency char(3), base_currency char(3)(KRW), rate DECIMAL(28,12)(1 quote = rate KRW), as_of DATETIME(6), provider_id BINARY(16) FK, price_source VARCHAR(32) CK | IX(quote_currency, as_of DESC) |
| price_current | instrument_id BINARY(16) PK, price_snapshot_id BINARY(16) FK, generation bigint, last_fetched_at / last_success_at / last_failure_at DATETIME(6) | 새 결과로만 전진. `last_fetched_at`으로 60초 캐시 판단 |
| daily_close (M9) | instrument_id BINARY(16) FK, trade_date date(그 시장의 거래일), open_price / high_price / low_price DECIMAL(28,10) NULL, close_price DECIMAL(28,10), currency char(3), provider_id BINARY(16) FK, price_source VARCHAR(32) CK(MOCK/LIVE), fetched_at DATETIME(6) | PK(instrument_id, trade_date). 장이 끝난 날만. 같은 날을 다시 받으면 덮어쓴다(정정) |
| fx_current | quote_currency char(3) PK, fx_snapshot_id BINARY(16) FK, generation bigint, last_fetched_at / last_success_at / last_failure_at DATETIME(6) | price_current와 같은 규칙(새 결과로만 전진, 60초 캐시, 실패 시 마지막 값 유지) |

## 5. 거래 원장

### ledger_entry
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | id·created_at·updated_at·version. 정정·삭제(`PATCH`·`DELETE /transactions/{id}`)의 If-Match 대상 |
| owner_user_id | BINARY(16) | NN | |
| account_id | BINARY(16) | NN, FK→asset_account | 복합 FK로 소유자 일치 |
| current_revision_id | BINARY(16) | FK→ledger_entry_revision | 최신 리비전 |
| deleted | boolean | NN | 삭제도 리비전으로 기록 |
| | | IX(account_id, deleted), IX(owner_user_id, updated_at) | 뒤 인덱스는 어드민의 마지막 입력 시각용 |

### ledger_entry_revision (불변)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | |
| entry_id | BINARY(16) | NN, FK→ledger_entry | |
| revision_no | integer | NN | U(entry_id, revision_no) |
| entry_type | VARCHAR(32) | NN, CK | OPENING_POSITION / BUY / SELL / CASH_IN / CASH_OUT / DIVIDEND / FEE / TAX / ADJUSTMENT |
| trade_date | date | NN | 미래 금지 |
| instrument_id | BINARY(16) | FK→instrument | 현금 전용이면 null |
| currency | char(3) | NN | |
| quantity | DECIMAL(28,10) | | BUY/SELL/OPENING은 양수 |
| unit_price / fee_amount / tax_amount / cash_amount | DECIMAL(28,10) | | |
| affects_cash | boolean | NN | BUY/SELL의 현금 반영 여부 |
| adjustment_target | DECIMAL(28,10) | | ADJUSTMENT의 맞출 값 |
| note | VARCHAR(200) | | |
| created_by | BINARY(16) | NN | 항상 소유자 |
| created_at | DATETIME(6) | NN | |

## 6. 포트폴리오

### portfolio
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| owner_user_id | BINARY(16) | NN, FK→app_user | U(id, owner_user_id) — 복합 FK 대상 |
| name | VARCHAR(60) | NN, CK(1~60자) | |
| description | VARCHAR(500) | CK(≤500자) | |
| base_currency | char(3) | NN, CK(='KRW') | |
| status | VARCHAR(32) | NN, CK | DRAFT / ACTIVE / ARCHIVED |
| current_plan_version_id | BINARY(16) | FK→portfolio_plan_version | |
| current_snapshot_id | BINARY(16) | FK→portfolio_snapshot | 새 결과로만 전진 |
| state_generation | bigint | NN | |
| held_real_assets | BOOLEAN | NN, 기본 false | 실물 계좌의 자산이 담긴 적이 있으면 true(V0089). 배정을 끝내거나 계좌를 지워도 되돌리지 않는다. AI 연결에서 막는 기준(INV-23) |
| | | IX(owner_user_id, status, created_at DESC, id DESC) | |

### portfolio_allocation
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| owner_user_id | BINARY(16) | NN | |
| portfolio_id | BINARY(16) | NN | FK(portfolio_id, owner_user_id)→portfolio |
| asset_slot_id | BINARY(16) | NN | FK(asset_slot_id, owner_user_id)→asset_slot |
| valid_from | DATETIME(6) | NN | |
| valid_to | DATETIME(6) | | null이면 활성 |
| quantity | DECIMAL(28,10) | CHECK > 0 | 배정한 수량·금액. null이면 전량 |
| average_cost | DECIMAL(28,10) | CHECK ≥ 0 | 이 포트폴리오에 담은 평균 단가(상장 통화). 현금이거나 모르면 null (V0082) |
| active_slot_id | BINARY(16) | 생성 컬럼 `IF(valid_to IS NULL, asset_slot_id, NULL)` STORED, U(active_slot_id, portfolio_id) | 포트폴리오마다 활성 배정 1개 |
| whole_slot_id | BINARY(16) | 생성 컬럼 `IF(valid_to IS NULL AND quantity IS NULL, asset_slot_id, NULL)` STORED, U | 전량 배정은 슬롯당 1개. 일부 합계 ≤ 보유는 애플리케이션이 계좌 잠금으로 보장 |
| | | CK(valid_to IS NULL OR valid_to >= valid_from), IX(portfolio_id, valid_from, valid_to) | |

### portfolio_plan_draft
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| portfolio_id | BINARY(16) | PK, FK→portfolio | 포트폴리오당 1개 |
| base_plan_version_id | BINARY(16) | FK→portfolio_plan_version | |
| targets_json | JSON | NN | 편집 편의용. 발행 시 정규화 행 생성 |
| report_title | VARCHAR(120) | NULL | 초안은 비어도 됨 |
| report_summary | VARCHAR(300) | NULL | 일반 텍스트 |
| thesis_markdown | MEDIUMTEXT | CK(CHAR_LENGTH ≤ 50,000) | 새 초안은 템플릿 섹션 뼈대 |
| change_reason | TEXT | | |
| default_tolerance_pp | DECIMAL(9,6) | NN, 기본 3 | |
| ai_written | BOOLEAN | NN, 기본 false | 마지막으로 AI 연결로 저장했으면 true(V0088). 사용자가 저장·발행하면 false |
| version | integer | NN | ETag `draft-vN` |
| updated_at | DATETIME(6) | NN | |

### portfolio_plan_version (불변)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | |
| portfolio_id | BINARY(16) | NN, FK→portfolio | |
| version_no | integer | NN | U(portfolio_id, version_no), IX(portfolio_id, version_no DESC) |
| effective_from | DATETIME(6) | NN | 서버 발행 시각 |
| default_tolerance_pp | DECIMAL(9,6) | NN | |
| report_title | VARCHAR(120) | NN, CK(1~120자) | 리포트 제목 |
| report_summary | VARCHAR(300) | NULL | 리포트 요약 |
| body_object_key | VARCHAR(512) | NN, U | 리포트 본문 파일의 S3 키(6.1). 본문은 DB에 두지 않음 |
| body_sha256 | CHAR(64) | NN | 본문 무결성 확인 |
| body_chars | integer | NN, CK(≤50,000) | |
| outline_json | JSON | NN | 발행 때 계산한 목차 `[{level, text, anchor}]`. 목록·표지를 S3 없이 그림 |
| reading_minutes | integer | NN | |
| change_reason | TEXT | NN | |
| created_by | BINARY(16) | NN, FK→app_user | |
| created_at | DATETIME(6) | NN | |

### portfolio_target (불변)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| plan_version_id | BINARY(16) | NN, FK→portfolio_plan_version | |
| kind | VARCHAR(32) | NN, CK | SECURITY / CASH |
| instrument_id | BINARY(16) | FK→instrument | |
| cash_currency | char(3) | | |
| target_weight_pct | DECIMAL(9,6) | NN, CK(0~100) | |
| tolerance_pp | DECIMAL(9,6) | NN, CK(0~100) | |
| target_key | VARCHAR(64) | NN, 생성 컬럼 STORED | `IF(kind='SECURITY', CONCAT('SECURITY:', BIN_TO_UUID(instrument_id, 1)), CONCAT('CASH:', cash_currency))`(CORE 8 항목 키, snapshot_item.target_key와 같은 형식) |
| | | PK(plan_version_id, target_key), CK(kind별 null 규칙: SECURITY면 instrument_id NN·cash_currency NULL, CASH면 반대) | nullable 컬럼 조합 UNIQUE는 MySQL에서 NULL을 서로 다르게 봐 중복을 막지 못하므로 생성 키로 고유를 건다. 발행 시 합계 정확히 100 |

### portfolio_review (불변)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| id | BINARY(16) | PK | |
| portfolio_id | BINARY(16) | NN, FK→portfolio | |
| plan_version_id | BINARY(16) | NN, FK→portfolio_plan_version | |
| reviewed_at | DATETIME(6) | NN | |
| decision | VARCHAR(32) | NN, CK | KEEP / REVISE / ABANDON |
| supporting_md / opposing_md | TEXT | | |
| next_check_at | DATETIME(6) | | |
| correction_of_review_id | BINARY(16) | FK→portfolio_review | 정정 시 이전 기록 |
| created_by | BINARY(16) | NN, FK→app_user | |

### portfolio_report / portfolio_report_draft / portfolio_report_revision (불변) / portfolio_report_instrument
추가 리포트. 투자 논리 리포트는 `portfolio_plan_version`에 있고 여기에 복사하지 않는다. 발행본 본문은 S3(6.1), 초안 본문은 DB.

| 테이블 | 컬럼 | 제약 |
|---|---|---|
| portfolio_report | (공통) id BINARY(16), portfolio_id BINARY(16), owner_user_id BINARY(16), status VARCHAR(32) CK(ACTIVE/ARCHIVED/DELETED), visibility VARCHAR(32) NN 기본 PRIVATE CK(PRIVATE/PUBLIC)(V0085, ADR 0029), hidden_by_operator boolean NN 기본 FALSE(V0086, 어드민 숨김), latest_revision_no integer NULL, latest_title VARCHAR(120) NULL, latest_summary VARCHAR(300) NULL, latest_published_at DATETIME(6) NULL, sort_title VARCHAR(120) NN(최신 발행 제목, 없으면 초안 제목, 없으면 빈 문자열), has_unpublished_draft boolean NN, deleted_at DATETIME(6) NULL, version integer | U(id, owner_user_id)(복합 FK 대상), 복합 FK(portfolio_id, owner_user_id)→portfolio(id, owner_user_id). 목록 keyset 인덱스: IX(owner_user_id, status, published_sort_at DESC, id DESC), IX(portfolio_id, status, published_sort_at DESC, id DESC), IX(owner_user_id, status, updated_at DESC, id DESC), IX(owner_user_id, status, sort_title, id), IX(visibility, status, published_sort_at DESC, id DESC)(공개 목록). `published_sort_at` = 생성 컬럼 `IFNULL(latest_published_at, '1000-01-01')` STORED(미발행을 최근 발행순 맨 뒤로 보내고 keyset 인덱스를 쓰기 위함). 100개 한도는 portfolio 행 잠금 후 COUNT |
| portfolio_report_draft | report_id BINARY(16) PK FK, base_revision_no integer NULL, report_title VARCHAR(120) NULL, report_summary VARCHAR(300) NULL, body_markdown MEDIUMTEXT CK(CHAR_LENGTH ≤ 50,000), ai_written BOOLEAN NN 기본 false(V0089, 마지막으로 AI 연결로 저장했으면 true), version integer NN, updated_at DATETIME(6) | 리포트당 1개. ETag `draft-vN`. 초안은 자주 바뀌고 낙관적 잠금이 필요해 DB에 둔다 |
| portfolio_report_revision | id BINARY(16), report_id BINARY(16) FK, revision_no integer, report_title VARCHAR(120) NN CK(1~120자), report_summary VARCHAR(300) NULL, body_object_key VARCHAR(512) NN U, body_sha256 CHAR(64) NN, body_chars integer NN, outline_json JSON NN, reading_minutes integer NN, plan_version_id BINARY(16) NULL FK→portfolio_plan_version(발행 당시 적용 계획), created_by BINARY(16) FK, created_at DATETIME(6) | U(report_id, revision_no). UPDATE·DELETE 금지(삭제·탈퇴 정리 제외) |
| portfolio_report_instrument | report_id BINARY(16) FK, instrument_id BINARY(16) FK | PK(report_id, instrument_id), IX(instrument_id, report_id). 리포트당 최대 10개 |

### report_tag / portfolio_report_tag
| 테이블 | 컬럼 | 제약 |
|---|---|---|
| report_tag | id BINARY(16), owner_user_id BINARY(16) FK→app_user, display_name VARCHAR(30) NN, normalized_name VARCHAR(30) NN(NFC·공백 정리·소문자), created_at, updated_at, version integer NN(이름 변경·삭제 If-Match) | U(owner_user_id, normalized_name), U(id, owner_user_id)(복합 FK 대상). 사용자당 200개는 app_user 행 잠금 후 COUNT. 정규화는 앱에서 하고 콜레이션에 기대지 않음(`utf8mb4_bin`) |
| portfolio_report_tag | report_id BINARY(16) FK, tag_id BINARY(16) FK, owner_user_id BINARY(16) NN | PK(report_id, tag_id), IX(tag_id, report_id), IX(owner_user_id, tag_id). 복합 FK(tag_id, owner_user_id)→report_tag(id, owner_user_id)와 복합 FK(report_id, owner_user_id)→portfolio_report(id, owner_user_id)로 남의 태그·리포트 연결 차단. 리포트당 최대 10개 |

- **태그 필터 쿼리:** "모두 포함"은 `report_id IN (SELECT report_id FROM portfolio_report_tag WHERE tag_id IN (:tags) GROUP BY report_id HAVING COUNT(*) = :n)`, "하나라도 포함"은 `EXISTS`. 둘 다 소유자 조건과 keyset 조건을 함께 건다. 필터 태그는 최대 10개.
- 태그 사용 횟수(자동 완성 정렬)는 저장하지 않고 조회 때 `COUNT`(사용자당 태그 ≤200, 리포트 수 제한으로 충분히 작음).

### report_object (S3 파일 추적)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| object_key | VARCHAR(512) | PK | 6.1 키 규칙 |
| owner_user_id | BINARY(16) | NN, FK→app_user | 탈퇴 정리용. S3 키에는 넣지 않음 |
| sha256 | CHAR(64) | NN | |
| byte_size | integer | NN | |
| status | VARCHAR(32) | NN, CK(PENDING/ATTACHED/DELETE_PENDING/DELETED) | |
| created_at / attached_at / delete_after / deleted_at | DATETIME(6) | | |
| | | IX(status, delete_after), IX(status, created_at) | |

### portfolio_snapshot / portfolio_snapshot_item / valuation_input_reference (불변)
| 테이블 | 컬럼 | 제약 |
|---|---|---|
| portfolio_snapshot | id BINARY(16), created_at DATETIME(6), portfolio_id BINARY(16) FK, valuation_at DATETIME(6), plan_version_id BINARY(16) FK, input_hash VARCHAR(255), calculation_version VARCHAR(255), generation bigint, total_value_krw DECIMAL(28,10) NULL, known_value_krw DECIMAL(28,10), calculation_status / freshness / price_source VARCHAR(32) CK, price_as_of_min / max DATETIME(6), unknown_asset_slot_ids JSON NULL(가격·환율이 없어 계산 못 한 슬롯, CORE 9), excluded_asset_slot_ids JSON NULL(제공자가 지원 안 해 뺀 슬롯, CORE 9), redaction_reason VARCHAR(32) NULL CK(ACCOUNT_DELETED/USER_WITHDRAWN), redacted_at DATETIME(6) NULL | 같은 입력·계획·계산 버전 중복 억제 U(portfolio_id, input_hash, plan_version_id, calculation_version), IX(portfolio_id, valuation_at DESC, id DESC) |
| portfolio_snapshot_item | snapshot_id BINARY(16) FK, target_key VARCHAR(255), value_krw DECIMAL(28,10) NULL, target_weight_pct / current_weight_pct / drift_pp DECIMAL(9,6) NULL, drift_state VARCHAR(32) CK(IN_BAND/OUT_OF_BAND/UNVERIFIED/NOT_CALCULABLE) | U(snapshot_id, target_key) |
| valuation_input_reference | snapshot_id BINARY(16) FK, reference_type VARCHAR(32) CK, reference_id BINARY(16), source_as_of DATETIME(6), generation bigint | 과거 스냅샷이 참조하는 원천은 정리 배치가 지우지 않음(계좌 삭제는 예외: 아래) |

- **금액 비우기(계좌 삭제·탈퇴, CORE 6):** 그 계좌를 참조하는 스냅샷(`valuation_input_reference`의 계좌·슬롯 참조로 찾음)에서 `total_value_krw`·`known_value_krw`와 snapshot_item의 `value_krw`·`current_weight_pct`·`drift_pp`를 NULL로, `redaction_reason`·`redacted_at`을 채운다. 이 UPDATE만 허용하고 다른 컬럼·다른 스냅샷은 건드리지 않는다. 삭제된 계좌의 참조 행은 지운다.

### 6.1 리포트 본문 객체 저장 규칙 (S3)
- **버킷:** 리포트 전용 비공개 버킷 하나(`REPORT_STORAGE_BUCKET`). 버킷 버전 관리 켬, 퍼블릭 액세스 차단, 서버 측 암호화(SSE-KMS 권장, 최소 SSE-S3), TLS만 허용하는 버킷 정책.
- **키:** `reports/v1/{kind}/{objectId}.md`. kind는 `plan`(투자 논리) 또는 `report`(추가 리포트), objectId는 새 UUID. 사용자 ID·이메일·포트폴리오 이름·제목을 키에 넣지 않는다. 키는 다시 쓰지 않는다.
- **객체:** `Content-Type: text/markdown; charset=utf-8`, 메타데이터는 `sha256`만. 덮어쓰기 금지(`If-None-Match: *` 조건부 쓰기). 크기 상한 = 50,000자 UTF-8 ≤ 200 KB.
- **발행 순서:** ① `report_object`에 PENDING 행 커밋 → ② S3 업로드 → ③ 한 트랜잭션에서 리비전(또는 계획 버전) 행 생성 + `report_object` ATTACHED. ② 실패면 발행 실패(503), ③ 실패면 파일은 PENDING으로 남아 정리 작업이 지운다. DB 행이 먼저 생기고 파일이 없는 상태는 만들지 않는다.
- **읽기:** API 서버가 S3에서 읽어 응답 본문으로 준다(브라우저에 presigned URL을 주지 않음, 소유권 검사·CSP를 같은 출처에서 유지). 읽은 본문의 sha256이 DB와 다르면 `500 REPORT_INTEGRITY_FAILED`로 기록하고 본문을 보여 주지 않는다. 불변이므로 api 프로세스 메모리 캐시 가능(소유권 검사는 캐시 앞에서).
- **삭제:** 리포트 삭제·포트폴리오 삭제(ADR 0033, 딸린 행도 모두 지움)·탈퇴 시 해당 파일을 DELETE_PENDING(`delete_after` = 지금 + 30일). REPORT_STORAGE_GC가 매일 DELETE_PENDING 만료분과 24시간 넘은 PENDING을 지우고 버전까지 삭제한다.
- **백업:** DB 백업 시점과 S3 버전 관리로 복구한다. DB를 과거 시점으로 복원하면 참조하는 키가 S3에 남아 있도록 DELETE_PENDING 보관 기간(30일)을 DB 백업 보관 기간 이상으로 둔다.

## 7. 핵심 제약 SQL

```sql
ALTER TABLE portfolio  ADD CONSTRAINT uq_portfolio_owner  UNIQUE (id, owner_user_id);
ALTER TABLE asset_slot ADD CONSTRAINT uq_asset_slot_owner UNIQUE (id, owner_user_id);

ALTER TABLE portfolio_allocation
  ADD CONSTRAINT fk_allocation_portfolio_owner FOREIGN KEY (portfolio_id, owner_user_id) REFERENCES portfolio (id, owner_user_id),
  ADD CONSTRAINT fk_allocation_slot_owner      FOREIGN KEY (asset_slot_id, owner_user_id) REFERENCES asset_slot (id, owner_user_id),
  ADD CONSTRAINT ck_allocation_interval CHECK (valid_to IS NULL OR valid_to >= valid_from);

-- MySQL에는 부분 인덱스(WHERE)가 없으므로 생성 컬럼 + UNIQUE로 보장한다(V0081).
ALTER TABLE portfolio_allocation
  ADD COLUMN quantity DECIMAL(28,10) NULL,
  ADD CONSTRAINT ck_allocation_quantity CHECK (quantity IS NULL OR quantity > 0),
  ADD COLUMN active_slot_id BINARY(16) AS (IF(valid_to IS NULL, asset_slot_id, NULL)) STORED,
  ADD COLUMN whole_slot_id BINARY(16) AS (IF(valid_to IS NULL AND quantity IS NULL, asset_slot_id, NULL)) STORED,
  ADD CONSTRAINT uq_allocation_active_slot_portfolio UNIQUE (active_slot_id, portfolio_id),
  ADD CONSTRAINT uq_allocation_whole_slot UNIQUE (whole_slot_id);
```

asset_slot·ledger_entry와 asset_account의 소유자 일치도 같은 복합 FK 방식으로 강제한다.

## 8. 커뮤니티·라벨

| 테이블 | 주요 컬럼 | 제약·규칙 |
|---|---|---|
| community_post | (공통), author_user_id BINARY(16) FK, public_profile_id BINARY(16) FK, instrument_id BINARY(16) NULL, title VARCHAR(120) CK(1~120자), body_markdown MEDIUMTEXT CK(≤20,000자), status VARCHAR(32) CK(VISIBLE/HIDDEN/DELETED) | instrument_id는 선택(V0087). IX(instrument_id, status, created_at DESC, id DESC). 공개 응답에 author_user_id 금지 |
| community_post_tag | post_id BINARY(16) FK, normalized_name VARCHAR(30) bin, display_name VARCHAR(30) bin CK(1~30자), position SMALLINT | PK(post_id, normalized_name), IX(normalized_name, post_id). 글당 10개는 앱에서 검사(V0087, ADR 0030) |
| community_comment | (공통), post_id BINARY(16) FK, author_user_id BINARY(16) FK, parent_comment_id BINARY(16) NULL, body_markdown TEXT CK(≤2,000자), status VARCHAR(32) CK | parent는 같은 post의 댓글(1단계). IX(post_id, status, created_at, id) |
| community_report | id, reporter_user_id BINARY(16) FK, target_type VARCHAR(32) CK, target_id BINARY(16), reason_code VARCHAR(32) CK, description TEXT, status VARCHAR(32) CK(OPEN/RESOLVED/DISMISSED), resolved_by BINARY(16) NULL(V0096 이전 기록), resolved_by_operator_id BINARY(16) NULL FK→operator_account(처리한 운영자, V0096), resolution_reason TEXT, created_at | 같은 신고자·대상·사유의 OPEN 신고는 생성 컬럼(`IF(status='OPEN', …, NULL)`) + U. 대상 유형별 무결성 검증 |
| user_block | blocker_user_id BINARY(16) FK, blocked_user_id BINARY(16) FK, created_at | U(blocker, blocked), CK(blocker <> blocked) |
| badge_preference | user_id BINARY(16) U FK, enabled boolean 기본 false, consent_version integer, version integer | |
| badge_hidden_instrument | user_id BINARY(16) FK, instrument_id BINARY(16) FK | U(user_id, instrument_id) |
| badge_snapshot | id, user_id BINARY(16) FK, instrument_id BINARY(16) FK, badge_code VARCHAR(32) CK, calculated_at, valid_until DATETIME(6), consent_version integer, ledger_generation bigint, price_source VARCHAR(32) CK | 응답 시 만료·동의 재검사 |

## 9. 배치

Spring Batch(6.x, Boot BOM 버전)와 함께 쓰는 것을 전제로 업무 큐 테이블과 Spring Batch 메타데이터를 나눈다. **업무 테이블은 `job_` 접두어**, Spring Batch 메타데이터는 `BATCH_` 접두어(대문자, 프레임워크 기본)로 이름이 겹치거나 헷갈리지 않게 한다.

### 9.1 업무 작업 큐

| 테이블 | 주요 컬럼 | 제약·규칙 |
|---|---|---|
| job_request | (공통), job_type VARCHAR(32) CK(PRICE_REFRESH/PRICE_SYNC/INSTRUMENT_SYNC/PORTFOLIO_RECALCULATE/BADGE_REBUILD/REPORT_STORAGE_GC/ACCOUNT_DELETION/HOUSEKEEPING/DAILY_CLOSE_SYNC), trigger_source VARCHAR(32) CK(SCHEDULE/PAGE_OPEN/BUTTON/ADMIN/SYSTEM), execution_mode VARCHAR(32) CK(SPRING_BATCH/LIGHTWEIGHT), actor_type VARCHAR(32) CK, actor_user_id BINARY(16) NULL, actor_operator_id BINARY(16) NULL FK→operator_account(운영자의 수동 실행, V0096. actor_type에 OPERATOR 추가), user_visible_owner_id BINARY(16) NULL, status VARCHAR(32) CK(QUEUED/RUNNING/SUCCEEDED/PARTIAL_FAILED/FAILED/STOP_REQUESTED/STOPPED/CANCELLED/RECOVERY_REQUIRED), priority smallint, frozen_parameters JSON, reason TEXT, dry_run boolean, source_request_id BINARY(16) NULL | IX(status, priority, created_at, id) — claim용, IX(actor_user_id, trigger_source, created_at) — 버튼 30초 간격·화면 열기 10초 합치기 판정 |
| job_task | (공통), job_request_id BINARY(16) FK, target_type VARCHAR(32) CK, target_id BINARY(16) NULL, target_key VARCHAR(255) NULL(종목 묶음 키), status VARCHAR(32) CK, fixed_parameters JSON, claimed_by VARCHAR(255), claimed_until DATETIME(6) | IX(status, claimed_until, created_at). `id`(UUID 문자열)가 Spring Batch identifying 파라미터 `taskId` |
| job_task_attempt | id, task_id BINARY(16) FK, attempt_no integer, batch_job_execution_id bigint NULL(SPRING_BATCH일 때 `BATCH_JOB_EXECUTION.JOB_EXECUTION_ID`), counts JSON(대상·성공·실패·건너뜀), error_code VARCHAR(255), started_at / ended_at DATETIME(6) | U(task_id, attempt_no), U(batch_job_execution_id). 상태·시각의 기준은 SPRING_BATCH면 `BATCH_JOB_EXECUTION`, LIGHTWEIGHT면 이 행. FK는 걸지 않는다(메타데이터 정리와 독립) |
| job_operation | id, job_request_id BINARY(16) FK, operation VARCHAR(32) CK(RESTART/STOP/CANCEL), actor_user_id BINARY(16) NULL FK(V0096 이전 기록), actor_operator_id BINARY(16) NULL FK→operator_account(V0096), reason TEXT, created_at | 어드민 A6 |
| job_schedule | (공통), name VARCHAR(255) U, job_type VARCHAR(32) CK, enabled boolean, local_run_time time, timezone VARCHAR(255)(Asia/Seoul), parameter_defaults JSON(최대 시도 횟수 `maxAttempts` 1~5 등), activated_at, last_planned_at DATETIME(6) | 실행 시각은 `local_run_time`(종목 마스터 시각은 DAILY_INSTRUMENT_SYNC 행). 변경할 때마다 job_schedule_revision에 사본 |
| market_data_setting | singleton_key VARCHAR(16) PK CK(='GLOBAL'), price_cache_ttl_seconds integer NN CK(30~600) 기본 60, refresh_button_cooldown_seconds integer NN CK(10~300) 기본 30, updated_by BINARY(16) NULL FK→app_user(V0096 이전), updated_by_operator_id BINARY(16) NULL FK→operator_account(V0096), updated_at DATETIME(6), version integer | 행 1개(jay 2026-12-21). 어드민 A6에서 바꾸고 환경변수는 최초 마이그레이션 기본값으로만 쓴다. api·worker는 매 요청 또는 짧은 주기(≤10초)로 읽는다 |
| market_data_setting_revision (불변) | id, created_at, version integer, price_cache_ttl_seconds, refresh_button_cooldown_seconds, actor_user_id BINARY(16) FK(V0096 이전), actor_operator_id BINARY(16) NULL FK→operator_account(V0096), reason TEXT | U(version). 변경 이력 |
| job_schedule_revision (불변) | id, created_at, schedule_id BINARY(16) FK, config_version integer, enabled, local_run_time, timezone, parameter_defaults JSON, actor_user_id BINARY(16) FK(V0096 이전), actor_operator_id BINARY(16) NULL FK→operator_account(V0096), reason TEXT | U(schedule_id, config_version). 어드민 A6 변경 이력 화면과 job_schedule_firing.config_version의 원본 |
| job_schedule_firing | schedule_id BINARY(16) FK, scheduled_for DATETIME(6), config_version integer, job_request_id BINARY(16) FK | U(schedule_id, scheduled_for) |
| price_fetch_inflight | instrument_id BINARY(16) PK, job_request_id BINARY(16), started_at DATETIME(6), expires_at DATETIME(6) | 종목별 single-flight 표시. 만료되면 다른 워커가 가져감 |
| resource_lease | resource_type VARCHAR(255), resource_id BINARY(16), owner_token VARCHAR(255), lease_until DATETIME(6), fencing_token bigint | PK(resource_type, resource_id) |
| idempotency_record | actor_scope VARCHAR(255), method VARCHAR(255), route VARCHAR(255), idempotency_key VARCHAR(255), request_hash VARCHAR(255), result_ref VARCHAR(255), expires_at DATETIME(6) | U(actor_scope, method, route, idempotency_key), 수명 24시간 |

- **실행 방식 구분:** PRICE_SYNC·INSTRUMENT_SYNC·DAILY_CLOSE_SYNC·REPORT_STORAGE_GC·ACCOUNT_DELETION·HOUSEKEEPING·관리자 수동 실행·대량 PORTFOLIO_RECALCULATE·BADGE_REBUILD는 `SPRING_BATCH`(재시작·단계 기록이 필요). 화면에서 생기는 PRICE_REFRESH와 단건 PORTFOLIO_RECALCULATE는 `LIGHTWEIGHT`(Spring Batch를 거치지 않는 워커 처리). 화면을 열 때마다 JobInstance를 만들면 메타데이터가 빠르게 불어나기 때문이다.
- **정리:** 끝난 `LIGHTWEIGHT` 요청은 7일, `SPRING_BATCH` 요청은 180일 보관 후 정리. 정리 순서는 업무 행 → `JobRepository`의 삭제 API로 메타데이터(직접 DELETE 금지). 미완료·RECOVERY_REQUIRED 인스턴스는 지우지 않는다(지우면 재시작이 새 실행이 됨).

### 9.2 Spring Batch 메타데이터 (`BATCH_*`)

| 테이블 | 용도 |
|---|---|
| BATCH_JOB_INSTANCE | JOB_NAME + JOB_KEY(identifying 파라미터 해시)로 인스턴스 식별. U(JOB_NAME, JOB_KEY) |
| BATCH_JOB_EXECUTION | 실행 시도. STATUS·EXIT_CODE·시각 |
| BATCH_JOB_EXECUTION_PARAMS | PARAMETER_NAME·PARAMETER_TYPE·PARAMETER_VALUE·IDENTIFYING. PK 없음 |
| BATCH_STEP_EXECUTION | 단계 실행·건수(READ/WRITE/SKIP 등) |
| BATCH_JOB_EXECUTION_CONTEXT / BATCH_STEP_EXECUTION_CONTEXT | 재시작 상태(SHORT_CONTEXT 2500자 + SERIALIZED_CONTEXT) |
| BATCH_JOB_INSTANCE_SEQ / BATCH_JOB_EXECUTION_SEQ / BATCH_STEP_EXECUTION_SEQ | MySQL 시퀀스 대용 단일 컬럼 테이블(`MySQLMaxValueIncrementer`) |

- **생성:** 쓰는 Spring Batch 버전 JAR의 `org/springframework/batch/core/schema-mysql.sql`을 그대로 Flyway 마이그레이션으로 복사한다(손으로 고치지 않음, 파일 머리에 버전 기록). Boot의 배치 스키마 자동 생성은 끈다. Spring Batch를 올릴 때는 해당 버전의 `migration-mysql.sql`이 있으면 Flyway로 적용한다.
- **우리 규약의 예외:** 이 테이블들은 BIGINT ID·프레임워크 타입·대문자 이름을 그대로 둔다(UUID `BINARY(16)`, `(공통)` 컬럼, snake_case 규칙 적용 안 함). 업무 테이블에서 FK로 참조하지 않는다.
- **인덱스 추가(공식 문서 권장, DDL에는 없음):** `BATCH_JOB_EXECUTION(JOB_INSTANCE_ID)`, `BATCH_STEP_EXECUTION(JOB_EXECUTION_ID, STEP_NAME)`. 별도 Flyway 파일로 둔다.
- **시간대:** 이 테이블의 시각은 JVM 기본 시간대의 `LocalDateTime`으로 저장되므로 api·admin·worker JVM을 `-Duser.timezone=UTC`로 띄운다.
- **문자셋:** 테이블 기본 `utf8mb4`. 이 테이블에 금융값·개인정보를 넣지 않는다(파라미터는 `taskId`·`jobType`·`dryRun`만, 대상 목록은 `job_task.fixed_parameters`에).
- **같은 DataSource·트랜잭션 매니저:** 메타데이터와 업무 테이블은 같은 MySQL·같은 `JpaTransactionManager`를 쓴다. chunk 커밋과 업무 쓰기가 한 트랜잭션으로 묶인다.

## 10. 탈퇴 (감사 로그 → `../admin/KHARMINE_DB.md` 2장)

| 테이블 | 주요 컬럼 | 제약·규칙 |
|---|---|---|
| account_deletion_request | id, user_id BINARY(16) FK, status VARCHAR(32) CK, policy_version VARCHAR(255), requested_at, processed_at, sanitized_error TEXT, job_request_id BINARY(16) NULL FK→job_request | 탈퇴 요청 트랜잭션에 ACCOUNT_DELETION 작업을 함께 저장. 처리 시 그 사용자의 `report_object`를 모두 DELETE_PENDING으로, 스냅샷 금액 비우기(6장), 이메일·비밀번호 해시 비우기(2장) 후 `WITHDRAWN` |

## 11. 인덱스·검증

- 위 표의 IX 외에는 실제 쿼리를 보고 추가한다. 모든 컬럼에 인덱스를 붙이지 않는다.
- 주요 목록 쿼리는 대표 데이터로 EXPLAIN을 확인하고 `docs/query-plans.md`에 기록한다.
- 통합 테스트는 H2가 아니라 MySQL Testcontainers(운영과 같은 버전)로 한다. 마이그레이션은 빈 DB 생성과 직전 버전 업그레이드를 모두 테스트한다.
- 역할·권한·기본 그룹은 일반 마이그레이션으로 만들고, 다시 실행해도 중복되지 않게 한다. 데모 계좌·거래·종목·시세·게시글은 local/test fixture 전용.
