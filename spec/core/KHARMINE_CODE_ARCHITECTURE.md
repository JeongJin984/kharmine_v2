# Kharmine 코어 코드 아키텍처

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 **구현 방법**(스택·구조·저장 방식·실행·CI·성능·시세 어댑터·개발 진행·보안 구현·배치 엔진)을 다룬다. 어드민 구현은 `../admin/KHARMINE_CODE_ARCHITECTURE.md`이며 이 문서의 스택·구조를 따른다.

---

## 1. 기술 스택

| 영역 | 기본값 (변경 가능) |
|---|---|
| 백엔드 | Java 21, Spring Boot 4.x 최신 정식(2026-12 기준 4.2), Spring MVC, Spring Security + Spring Session JDBC |
| DB 접근 | Spring Data JPA + 복잡 조회·큐는 명시적 SQL |
| 배치 | Spring Batch 6.x (Boot BOM 버전, JDBC JobRepository) |
| 파일 저장 | 리포트 본문: **Amazon S3**(jay 2026-12-21), AWS SDK for Java 2.x S3 클라이언트(BOM 고정). 로컬·테스트는 S3 호환 서버 |
| DB | **MySQL 9.7 LTS**(InnoDB, utf8mb4), Flyway(`flyway-mysql` 모듈), MySQL Connector/J |
| 빌드 | Gradle Wrapper, Kotlin DSL, Java Toolchain |
| 사용자 프런트 | React 19, TypeScript, Vite, Node 24, npm lockfile, React Router, TanStack Query |
| Admin 화면 | **Thymeleaf** 서버 렌더링(`admin` 모듈, **별도 실행 앱·별도 프로세스**(jay 2026-12-21), React 미사용). jay 결정 2026-12-21. 세부는 `../admin/KHARMINE_CODE_ARCHITECTURE.md` 2장 |
| 검증 | 서버 Bean Validation, 프런트 스키마 검증 |
| Markdown | 원시 HTML 끈 렌더러 + 허용 목록 정화 |
| 테스트 | JUnit, Spring 통합, Testcontainers MySQL(운영과 같은 버전, H2 금지), Vitest, Testing Library, Playwright |
| API 계약 | OpenAPI 3.x + 계약 테스트 |
| 로컬 | Docker Compose: mysql, migrate(core 이미지를 `migrate` 프로필로 실행해 Flyway만 적용하고 종료), api(core 앱), admin(admin 앱), worker(worker 앱), web, objectstore(S3 호환). 메일 서버는 없다(앱이 메일을 보내지 않는다, ADR 0036) |

- 부트스트랩 시 호환 정식 패치 버전으로 **구체 고정**. `latest`·`+`·SNAPSHOT·느슨한 태그 금지. 근거는 `docs/dependencies.md`.
- Spring Security·Spring Batch 버전을 Boot BOM과 무관하게 교차 지정하지 않는다. Spring Boot 4.x 요구사항, Node 릴리스, MySQL 지원 상태는 공식 문서로 확인. Flyway·Spring Boot 관리 버전이 MySQL 9.7을 지원하는지 부트스트랩 때 확인하고, 안 되면 MySQL 8.4 LTS로 내리고 ADR에 남긴다.
- 기존 저장소가 있으면 구조·의존성을 먼저 조사하고 스택을 임의로 바꾸지 않는다. 새 결정은 `docs/adr/`에 기록.

## 2. 아키텍처 결정

| ID | 결정 |
|---|---|
| D-01 | 모듈형 단일 코드베이스(Gradle 모듈 5개: common·core·admin·worker·mcp, 6장), 실행 프로세스 4개: api(core 앱)·admin(admin 앱)·worker·mcp(AI 연결, ADR 0031). **첫 버전은 각각 1개만 띄운다**(jay 2026-12-21). 그래서 요청 제한(로그인·글쓰기)은 api·admin 각자 메모리(로그인 한도도 프로세스별로 센다), 운영자 키 토큰 버킷은 worker 메모리에 둔다. 여러 개로 늘릴 때는 이 둘을 DB로 옮기는 ADR이 먼저다 |
| D-02 | MySQL = 원천·세션·작업 큐 (D-03 Redis 불필요). DB 선택은 jay 결정(2026-12-21), 원본의 PostgreSQL을 대체 |
| D-04 | 금액·수량·환율 Decimal. float/double 금지 |
| D-05 | UTC Instant 저장, 서비스 날짜·화면 시간대 별도 |
| D-14 | API는 저장 데이터만 조회. 화면 조회 중 시세 제공자 호출 금지. 예외는 계좌 불러오기 하나(8.2) |
| D-18 | 데이터 검증 통과와 배치 코드 종료를 별도 판단 |
| D-20 | 운영자 키로 하는 외부 연동은 `MarketDataAdapter` 하나. 사용자 키로 하는 잔고 조회는 `BrokerAccountReader`로 분리(jay 2026-12-28, ADR 0020) |
| D-21 | 발행된 리포트 본문은 S3, 메타·목차·태그·초안은 MySQL(jay 2026-12-21). 목록·필터·페이지네이션은 DB만으로 처리 |

## 3. 배포 구조

```text
Browser
  ├─ /            → web 정적 파일
  ├─ /admin/*     → Admin 앱 (Thymeleaf) ──▶ MySQL
  ├─ /api/v1/*    → API 서버 (core 앱) ──▶ MySQL ◀── Batch Worker ──▶ MarketDataAdapter (MOCK / LS_SEC 시세 …)
AI 앱
  └─ /mcp         → MCP 앱 (mcp 앱) ──▶ MySQL
```

- web·API·Admin 화면은 동일 출처(리버스 프록시가 `/`는 web, `/api/v1/*`는 API 서버, `/admin/*`는 Admin 앱으로). Admin 앱은 시세 제공자·S3를 부르지 않는다(작업은 DB 큐에 넣고 worker가 처리). 별도 출처가 필요할 때만 명시적 CORS 허용 목록.
- 재계산 같은 긴 작업은 API 요청 안에서 끝내지 않고 요청을 저장한 뒤 `202 Accepted`.
- 워커에는 공개 관리 API를 두지 않는다. 작업은 DB 작업 큐(`job_request`/`job_task`)로 전달.
- DB 마이그레이션 파일은 common(`db/migration`)에 두고, 전용 migrate 작업(core 이미지, `migrate` 프로필, 마이그레이션 계정)이 실행. API·워커 시작 시 스키마를 만들거나 바꾸지 않는다(`ddl-auto=validate`).

## 4. 숫자·시간 구현 규약

- Java 금융 계산은 `BigDecimal`. float/double은 차트 좌표 생성에만.
- DB: 금액·수량·가격 `DECIMAL(28,10)`, 환율 `DECIMAL(28,12)`, 비중·이탈폭 `DECIMAL(9,6)`.
- 중간 나눗셈은 소수점 18자리 `HALF_EVEN`, 저장할 때 컬럼 scale로 마지막에 반올림. 표시용 반올림 값을 계산에 재사용하지 않는다. 화면은 보여 줄 자리에서 자르지 않고 반올림한다(5부터 올림, `shared/format.ts`).
- 시간: Java `Instant` ↔ MySQL `DATETIME(6)`(UTC로 저장, 세션 시간대 `+00:00`, JDBC `connectionTimeZone=UTC`). DB 컬럼은 시간대를 담지 않으므로 시장 시간대가 필요하면 별도 컬럼. 테스트는 주입 가능한 `Clock`.

## 5. 데이터 모델

테이블·컬럼·제약·인덱스는 [`KHARMINE_DB.md`](KHARMINE_DB.md).

### 5.1 리포트 본문 저장소 (S3)

- 규칙(버킷·키·발행 순서·읽기·삭제·백업)은 DB 문서 6.1. 코드는 common `application` 패키지의 `ReportBodyStore` 인터페이스(`put(key, bytes, sha256)`, `get(key)`, `delete(key)`) 뒤에 두고, S3 구현은 `integrations` 패키지에 둔다. `domain`은 S3를 모른다.
- **구현:** AWS SDK for Java 2.x `S3Client`. 업로드는 `PutObject` + `If-None-Match: *`(조건부 쓰기), `ChecksumAlgorithm.SHA256`. 운영은 IAM 역할 자격 증명이 기본이다. AWS 밖의 서버에서는 IAM 역할을 쓸 수 없으므로 그 버킷의 `reports/v1/*` 권한만 가진 전용 IAM 사용자의 키를 **파일로만** 준다(환경변수 금지, 운영에서 `AWS_SECRET_ACCESS_KEY`가 있으면 시작 실패. ADR 0035, jay 2026-12-29). 로컬은 `REPORT_STORAGE_ENDPOINT` + path-style 접근.
- **권한 최소화:** api 역할은 `reports/v1/*`에 `PutObject`·`GetObject`만, worker(REPORT_STORAGE_GC) 역할만 `DeleteObject`·`DeleteObjectVersion`·`ListBucketVersions`(prefix 제한). 버킷 정책으로 TLS 강제·퍼블릭 차단.
- **타임아웃·재시도:** 연결 2초·요청 5초, SDK 기본 재시도(최대 3회). 발행 API 요청 안에서 업로드하는 것은 허용(사용자 데이터 저장이며 외부 시세 호출이 아니라 D-14와 무관). 실패는 503으로 돌려주고 멱등키로 재시도.
- **캐시:** 발행본은 불변이라 api 메모리 LRU 캐시(키 = object_key, 상한 64 MB) 허용. 소유권 확인 뒤에만 캐시를 읽는다.
- **로컬 S3 호환 서버:** MinIO는 2025년 말 커뮤니티판을 소스 공개만으로 바꿔 유지되는 공식 이미지가 없으므로 기본값으로 삼지 않는다. 부트스트랩 때 SeaweedFS·Garage 등 유지되는 S3 호환 서버 중 조건부 쓰기(`If-None-Match`)·버전 관리를 지원하는 것을 골라 버전을 고정하고 ADR에 남긴다. 지원하지 않으면 해당 테스트는 실제 AWS 승인 환경에서만 돌리고 `미실행` 사유를 적는다.
- **목차·읽기 시간:** 발행 시 common `domain`의 순수 함수로 계산해 `outline_json`·`reading_minutes`에 저장한다(목록·표지는 S3를 읽지 않음).

## 6. 저장소·실행


```text
kharmine/
├── README.md, .env.example, .gitignore, compose.yaml
├── scripts/      dev/(개발: dev-init.sh, run.sh, build.sh, verify.sh, scan.sh, bootstrap-dev-user.sh, reset-dev-data.sh, live-contract.sh, perf/, backup/) · ops/(운영: deploy.sh·deploy.bat = 검증 → 이미지 → 배포(ADR 0034), aws/)
├── docker/       mysql/init/, compose/{ci,build,deploy,deploy.market-data,deploy.mysql,deploy.report-storage,deploy.tls,infra}.yaml (배포 파이프라인 단계별 compose 파일, ADR 0034)
├── backend/      (Gradle KTS, 모듈 5개: 서비스별로 묶음, jay 2026-12-21, 2026-12-29)
│   ├── common/   라이브러리. 도메인 규칙·계산(domain), JPA 엔티티·저장소·Flyway 마이그레이션(persistence), 시세 어댑터·S3(integrations), 유스케이스(application)
│   ├── core/     실행 앱(api 프로세스). 사용자 REST API `/api/v1/**`
│   ├── admin/    실행 앱(admin 프로세스). Thymeleaf 컨트롤러·templates, `/admin/**`
│   ├── worker/   실행 앱(worker 프로세스). Spring Batch 작업·큐 claim·스케줄러
│   └── mcp/      실행 앱(mcp 프로세스). AI 앱이 붙는 `/mcp` (14장)
├── frontend/     src/{app,api,features/{auth,accounts,transactions,assets,market-data,portfolios,reports,community,settings},shared,test}, e2e/  (사용자 화면만)
├── fixtures/     mock-market-data/, sample-ledgers/, expected-results/
└── docs/         openapi.yaml, architecture.md, dependencies.md, implementation-status.md,
                  test-results.md, query-plans.md, threat-model.md, operations-runbook.md, adr/
```

- **모듈 규칙:** 모듈은 서비스(실행 단위) 기준으로 최소한만 둔다. 의존 방향은 `core → common`, `admin → common`, `worker → common`, `mcp → common`뿐이다. core·admin·worker·mcp끼리 서로 의존하지 않는다(core는 admin 없이 빌드·테스트·동작). 세션 인증 주체 등 프로세스 간에 공유하는 직렬화 클래스는 common에 둔다. 계층 경계는 모듈 대신 common 안의 패키지로 나눈다: `domain`(순수 규칙·계산, Spring·JPA·외부 DTO 모름) ← `application`(유스케이스·트랜잭션) ← `persistence`·`integrations`(어댑터). 이 의존 방향은 ArchUnit 테스트로 강제하고 CI에서 실패시킨다. 시세 제공자·S3 코드는 `integrations` 패키지에만 둔다. api(core)·worker는 같은 유스케이스를 쓰고, core가 worker 클래스를 직접 실행하지 않는다. 큐 요청과 업무 변경은 원자적. 프런트는 서버 계산값만 표시(초안 입력 검증 제외). Controller에 계산·원장 합산 금지.
- **로컬 실행:** `./scripts/dev/dev-init.sh` → `docker compose --profile dev up --build` → `./scripts/dev/bootstrap-dev-user.sh` → `./scripts/dev/verify.sh`. dev-init은 기존 .env 덮어쓰기 금지. bootstrap은 대화형 입력(명령줄 인수·로그에 비밀번호 금지), 고정 admin/admin 금지. 외부 키 없이 P0 전체 동작. DB 포트는 localhost 바인딩. reset은 local + 재확인, 운영 불가.
- **환경변수:** APP_ENV(local·test·stage·prod. stage는 서버에 올려 내부에서 확인하는 환경이고 비밀값 규칙은 운영과 같다, ADR 0037), APP_PUBLIC_ORIGIN, DB_URL(`jdbc:mysql://…`)/USERNAME/PASSWORD, MARKET_DATA_PROVIDER=MOCK|LS_SEC, MARKET_DATA_APP_KEY_REF·MARKET_DATA_APP_SECRET_REF(운영자 시세 키의 위치, `file:` 경로. 로컬은 `.env`의 LS_SEC_APP_KEY·LS_SEC_APP_SECRET을 Compose secret 파일로 worker에만 연결), LS_SEC_OVERSEAS_ENABLED=true, ACCOUNT_IMPORT_ENABLED(계좌 불러오기, core만. 코드 기본 false, 로컬 Compose는 true. 운영·공개 주소에서 true면 시작 실패), REPORT_STORAGE_BUCKET, REPORT_STORAGE_REGION, REPORT_STORAGE_ENDPOINT(local/test 전용, 운영에서 설정 시 시작 실패), REPORT_STORAGE_KMS_KEY_ID, BATCH_SCHEDULER_ENABLED, BATCH_TIMEZONE=Asia/Seoul, PRICE_SYNC_LOCAL_TIME=23:59:00, PRICE_CACHE_TTL_SECONDS=60·PRICE_REFRESH_BUTTON_COOLDOWN_SECONDS=30(초기값만, 이후 기준은 DB `market_data_setting`), SESSION_IDLE_TIMEOUT, SESSION_ABSOLUTE_TIMEOUT, BADGE_FRESHNESS_HOURS, RETENTION_POLICY_VERSION, PRODUCTION_READINESS_APPROVED. 운영에서 MOCK 시세·개발 키·보안 쿠키 해제·게이트 미승인이면 시작 실패. local/test/stage/prod 분리.
- **CI:** 포맷·정적 검사 → 프런트 타입 → 도메인 단위 → MySQL 통합 → API 계약 → 프런트 컴포넌트 → 모의 E2E → 빌드 → 의존성·비밀값 검사. 불변조건 테스트 실패 시 빌드 실패. 실제 시세 제공자 네트워크는 CI 의존성 아님.
- 테스트 수준·대상은 `KHARMINE_TEST.md` 6장.
- CI에서 테스트를 실행하지 못했으면 `미실행`과 이유를 기록하고 통과로 쓰지 않는다. live sandbox 계약 테스트는 별도 승인 환경.

## 7. 성능·관찰

- **성능 목표(측정용):** 4 vCPU/8 GiB, 사용자 100·계좌 500·거래 100만·시세 대상 종목 2,000, 동시 20명(화면 열 때마다 갱신 요청), 저장 데이터 조회 API p95 ≤ 1초·오류율 < 1%. N+1·무제한 fetch·전체 COUNT 남용 검사, 프런트 최초 로딩에 전체 거래 금지.
- **지표:** job_request_total{jobType,status}, job_task_duration, provider_error_total, price_lag_seconds, instruments_stale_total, price_missing_total, queue_oldest_age_seconds, lease_lost_total, ledger_cache_mismatch_total, valuation_failed_total, authentication_failed_total, authorization_denied_total, report_storage_error_total{operation}, report_object_pending_total. 계좌·이메일·사용자 ID·taskId를 label로 쓰지 않음. traceId/requestId 연결.
- 시세 제공자 호출 한도(8장)가 PRICE_SYNC 소요 시간의 상한이다. 대상 종목 수 × 한도로 갱신 시간을 추정하고 측정한다.
- 실제 측정 환경·데이터 생성 방법·콜드/웜 캐시 여부를 결과에 기록. 배치 외부 API 응답 시간을 일반 API 목표와 섞지 않는다. 정확성을 희생하는 캐시로 수치를 맞추지 않는다.

## 8. 시세 제공자 어댑터

- **선택:** `MARKET_DATA_PROVIDER` 설정으로 하나를 고른다. 코어는 `MarketDataAdapter`만 알고 제공자를 모른다. 제공자 교체는 어댑터 추가 + `provider_instrument_map` 채우기로 끝나야 한다.
- **화면 갱신(PRICE_REFRESH):** `POST /market-data/refreshes`가 범위(화면)에서 종목을 정해 `job_request`(trigger_source PAGE_OPEN/BUTTON)를 저장하고 202. 응답의 `refreshId`는 이 job_request ID다. 워커가 처리한다. API 요청 안에서 제공자를 부르지 않는다(D-14).
  - **캐시:** `price_current.last_fetched_at`이 60초 이내인 종목은 건너뜀(DB `market_data_setting.price_cache_ttl_seconds`, 기본 60, 어드민 A6에서 변경).
  - **single-flight:** 같은 종목이 이미 대기·진행 중이면 새로 부르지 않고 그 결과를 기다린다(종목별 진행 표시를 DB에 둠).
  - **전역 한도:** 워커(1개, D-01) 메모리에 제공자 한도의 토큰 버킷 하나(전 사용자 공유, 예: `t1102` 10건/초). 23:59 PRICE_SYNC도 같은 버킷을 쓰되 화면 요청을 먼저 처리한다(우선순위 큐).
  - **사용자 한도:** 버튼 30초 1회, 화면 열기 요청은 같은 범위 10초 안 중복이면 합친다. 앞선 요청에 없는 종목·통화가 지금 필요하면 중복이 아니다.
  - 프런트는 `refreshId`를 1~2초 간격으로 조회(최대 30초)하고, 끝나면 해당 화면 데이터를 다시 불러온다.
- **키:** 운영자 키 1쌍을 비밀 저장소 참조(`MARKET_DATA_APP_KEY_REF`, `MARKET_DATA_APP_SECRET_REF`)로 주입한다. DB·로그·응답·화면에 두지 않는다. 키 로테이션은 설정 교체 + 재시작.
- **MockMarketDataAdapter(`MOCK`):** fixture + 주입 `Clock`으로 결정적 가격·환율. `KHARMINE_TEST.md` 2장 장애 시나리오 재현.

### 8.1 LS증권 시세 (`LS_SEC`, 첫 후보)

> 2026-12-28 공식 TR 명세(`tr-guides.json`)로 확인했다. 확인하지 못한 점은 ADR 0017에 있다. 운영자 키로는 **계좌·잔고·체결 TR을 부르지 않는다**(코드가 막는다).

- **엔드포인트:** REST `https://openapi.ls-sec.co.kr:8080`, 경로는 TR마다 다르다: `t1102` `/stock/market-data`, `t8436` `/stock/etc`, `t3521` `/stock/investinfo`, `g3101`·`g3190` `/overseas-stock/market-data`, 일별 종가(M9) `t8410` `/stock/chart`·`g3204` `/overseas-stock/chart`(초당 1). 실시간 WebSocket은 범위 밖.
- **토큰:** `POST /oauth2/token`, form-urlencoded `grant_type=client_credentials`, `appkey`, `appsecretkey`, `scope=oob`. 응답 `expires_in`은 86400이지만 공식 안내는 "익일 07시까지"이므로 07:00 KST 전후 만료로 가정. 워커가 발급·메모리 캐시, PRICE_SYNC 시작 시 새로 확인.
- **요청 헤더:** `authorization: Bearer <token>`, `content-type: application/json; charset=utf-8`, `tr_cd`, `tr_cont`(연속조회 Y/N), `tr_cont_key`.
- **사용 TR:** `t1102` 현재가 → `getPrices`(price_type LAST. 가격 시각이 응답에 없어 받은 시각을 asOf로 쓴다), `t8436` 종목 마스터 → INSTRUMENT_SYNC(`provider_instrument_map`, KRX MIC `XKRX`), `t3521` 환율 → `getFxRates`(달러 `USDKRWSMBS`, 엔 `JPYKRWCOMP`, 위안 `CNYKRWCOMP`. 원화 직접 고시만 쓴다. 유로는 고시일이 없어 미지원). 미국은 `g3101` 현재가와 `g3190` 종목 목록(기본으로 켬, jay 2026-12-28). 나스닥은 MIC `XNAS`(거래소코드 82, 목록 거래소구분 2), 뉴욕·아멕스는 LS가 한 거래소코드(81)로 주므로 운영 MIC `XNYS` 하나로 묶는다(목록 거래소구분 1·3을 이어 읽는다. jay 2026-12-30, ADR 0040).
- **초당 한도(공식 명세):** `t1102`·`g3101`·`g3190` 10, `t8436` 2, `t3521` 1. 어댑터가 TR마다 앞 응답 뒤에 간격을 둔다. 한도 초과 응답은 429와 같이 처리. 거부된 토큰은 새로 받아 한 번만 다시 부른다.
- **미확인:** 약관상 시세 재표시 허용(GATE-02·05).
- **매핑:** 가격 문자열 → `BigDecimal`(부동소수점 파싱 금지). 응답 원문은 저장하지 않는다.

### 8.2 계좌 불러오기 (`BrokerAccountReader`, ADR 0020)

- **흐름:** `POST /account-imports/preview`(키 → 잔고, 저장 없음) → 화면 → `POST /account-imports`(보유 목록만, 키 없음). 두 요청을 잇는 서버 상태는 없다.
- **요청 스레드에서 부른다.** worker에 넘기려면 키를 `job_*`에 써야 하므로 쓰지 않는다. DB 트랜잭션 밖에서 부르고, 동시 4건·사용자당 분당 5회로 제한한다. 구현은 core에만 빈으로 만든다(admin·worker에는 없다).
- **키:** 요청마다 새 클라이언트를 만들고 버린다. 요청 DTO와 `Credentials`의 `toString`은 값을 내지 않는다. 멱등키를 받지 않아 본문 해시도 남지 않는다. 발급한 토큰은 폐기(`/oauth2/revoke`)하지 않고 버린다: 같은 앱키의 다른 프로그램 토큰에 어떤 영향이 있는지 명세에 없다.
- **LS TR(2026-12-28 공식 명세):** `t0424`(`/stock/accno`, 초당 2, 체결기준 `chegb=2`, 평균단가 `prcgb=1`, 현금은 `sunamt1` 추정 D2예수금), `COSOQ00201`(`/overseas-stock/accno`, 초당 1, 통화 ALL). 계좌번호·계좌명·비밀번호 항목은 읽지 않는다.
- **화면:** 키는 입력 컴포넌트의 상태에만 둔다. `type=password`는 브라우저가 저장을 권하므로 쓰지 않고 글자만 가린다.
- **미확인:** 실제 계좌 응답(필드 값의 모양, 해외 미신청 계좌의 오류, 해외 외화 예수금의 결제 기준).

## 9. 개발 진행

- 아래 마일스톤 순서로 코드·마이그레이션·테스트·문서를 함께 작성한다. 진행은 `docs/implementation-status.md`에 요구사항 ID·테스트 ID로 기록(`| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |`), 결정은 `docs/adr/`(ID/배경/대안/선택/영향/되돌리기/관련 요구사항).
- 상태 값: `NOT_STARTED`, `IN_PROGRESS`, `IMPLEMENTED_MOCK`, `IMPLEMENTED`, `BLOCKED_EXTERNAL`, `DEFERRED`. TODO 메서드·무조건 성공 API·가짜 CRUD·화면만 있는 기능은 IMPLEMENTED 아님.
- 완료 보고: 실제 실행한 명령, 통과·실패 테스트, 남은 범위, 외부 의존성을 구분. 미실행 테스트는 `미실행`+이유.

| M | 작업 | 완료 기준 |
|---|---|---|
| M0 저장소 | 구조(backend 모듈 + ArchUnit 의존 규칙)·버전 고정·Compose·Flyway·core/worker/web 골격·ADR·진행표·Decimal/시간/오류/인증 경계 | 빈 DB 마이그레이션, 전 서비스 기동, 단위·통합 테스트 각 1개+ 통과, 외부 키 불필요 |
| M1 인증·소유권 | 관리자 계정 생성·일회용 비밀번호 설정 링크·로그인·세션·CSRF, 매 요청 상태 확인, 소유권 공통 정책 (권한 모델은 어드민 A1과 함께) | AT-01~05, 09. 가짜 JWT·프런트 전용 검사 없음, 기본 비밀번호 커밋 없음 |
| M2 원장·시세 | 기록용 계좌·종목 카탈로그·거래 원장·보유 캐시, 정정 리비전, MockMarketDataAdapter, 큐·lease·Batch, 23:59 PRICE_SYNC·INSTRUMENT_SYNC, 장애 시나리오 | 입력한 데이터 UI 조회, AT-11~14, 30~43, 54~56, 63~67. 가격 실패≠0원, 보유=원장 합계 |
| M3 포트폴리오 | 전량·일부 배정·이동·보관, 초안·불변 버전, 투자 논리 리포트·추가 리포트(편집·미리보기·전용 뷰어·태그·목록 페이지네이션, 본문 S3), 안전 Markdown·점검, 현재·과거 평가, 품질 표시 | AT-15~29, 45, 58, 68~80 + 속성 테스트, fixture 45/25/20/10 · +5/−5/0/0 |
| M4 커뮤니티 | 글·댓글·신고·차단·숨김, 가명 DTO, 동의·라벨(본인 입력 기준), 만료·철회 억제 | AT-25, 46~51, 금융정보 누출 없음 |
| M5 Admin | 어드민 아키텍처 문서 3장 | |
| M6 P0 인수 | 전체 E2E, 비밀·의존성·접근 검사, 쿼리 검토, README·OpenAPI·결과 정리 | 필수 AT 통과, README만으로 재현, 미통과 게이트·BLOCKED_EXTERNAL 명시 |
| M7 P1 | 실제 시세 어댑터(첫 후보 LS 시세 TR) + 환율 제공자 (선행: 공식 문서 확인, 운영자 키, 약관상 시세 재표시 허용 여부) | 계약 테스트, 휴장·한도 처리, MFA·백업 검증, GATE-02·05 승인 전에는 내부용 |
| M8 AI 연결 | AI 연결 키, `mcp` 모듈, 가상 계좌·자산·포트폴리오·리포트 도구, 실물 차단, 설정 화면, 초안 표시 (14장, ADR 0031·0032·0033) | AT-102~118, 실제 MCP 클라이언트로 연결. 외부 키 불필요 |
| M9 수익률 그래프 | 일별 종가 저장(`daily_close`)과 DAILY_CLOSE_SYNC, 어댑터 `getDailyCloses`(MOCK·LS `t8410`·`g3204`), 수익률 계산(domain), `GET /portfolios/{id}/returns`, 개요 화면 그래프·메모, 거래내역 날짜 링크 (ADR 0041) | AT-127~136, 실제 키 계약 테스트. Mock만으로 끝남 |

마일스톤별 필수 AT 전체 목록은 `KHARMINE_TEST.md` 7장.

**산출물:** backend API·worker·frontend, 빈 DB부터의 Flyway, Compose·초기화 스크립트, 모의 시세 어댑터·장애 fixture, OpenAPI + 계약 테스트, 인수·E2E·보안·동시성·멱등 테스트, README·의존성 목록·ADR·Runbook, 요구사항별 진행표(`| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |`), 실제 실행 결과와 미실행 항목.

## 10. 보안 구현

- **비밀번호:** Argon2id(64 MiB, 반복 3, 병렬 1). 한 번에 64 MiB를 쓰므로 프로세스당 동시 계산은 2개로 묶고, 5초 안에 차례가 오지 않으면 429 `RATE_LIMITED`. 계산은 DB 트랜잭션 밖에서 한다.
- **계정 생성·비밀번호 설정 링크(ADR 0036):** 공개 가입 엔드포인트와 메일 발송 코드는 없다. 관리자 앱이 계정을 만들 때 `PENDING_VERIFICATION` 상태로 넣고, 비밀번호 해시에는 아무도 모르는 무작위 값의 해시를 넣는다. 링크는 `<APP_PUBLIC_ORIGIN>/password-reset#token=…`이고 토큰은 URL 조각(#) 뒤에 둬 접근 로그·프록시 로그에 남지 않게 한다. 토큰은 해시만 저장하고 24시간·일회용이며, 새로 발급하면 그 사용자의 안 쓴 토큰을 모두 못 쓰게 한다. 링크를 보여 주는 관리자 화면은 리다이렉트하지 않고 POST 응답에서 바로 그린다(flash에 넣으면 세션 테이블에 평문으로 남는다). `POST /password-resets`가 비밀번호를 바꾸고, 새 계정이면 `ACTIVE`로 바꾸고, 그 사용자의 세션과 AI 연결 키를 지운다.
- **최초 관리자:** 일회성 명령으로 **운영자 계정**을 만든다(회원 계정과 테이블이 다르다, ADR 0039). 로컬은 `.env`의 `BOOTSTRAP_ADMIN_*`(seed) 또는 `./scripts/dev/bootstrap-dev-user.sh`, 배포된 스택은 `./scripts/ops/deploy.sh bootstrap-admin`(이메일·이름을 묻고 일회용 비밀번호 설정 링크 `<APP_PUBLIC_ORIGIN>/admin/password#token=…`를 출력한다). `iam:manage`를 가진 활성 운영자가 한 명도 없을 때만 동작한다.
- **세션 쿠키:** `HttpOnly`, 운영 `Secure`, `SameSite=Lax`, `Path=/`. 로그인 시 세션 ID 회전. 세션은 Spring Session JDBC. 서비스(api) 쿠키는 `KHARMINE_SESSION`, 관리자 페이지(admin) 쿠키는 `KHARMINE_ADMIN_SESSION`(`Path=/admin`)으로 따로이고, 세션에 담는 주체 종류도 달라 서로 통하지 않는다(ADR 0039).
- **브라우저 저장:** `localStorage`에 토큰 저장 금지. 금융·세션·개인화 커뮤니티 응답 `Cache-Control: no-store`.
- **CSRF 유지**(SPA라고 끄지 않음). `GET /api/v1/csrf-token`으로 토큰·헤더명 발급, 로그인·로그아웃 후 재요청.
- **AI 연결 키:** mcp 앱만 받는다. `Authorization: Bearer`로만 받고 SHA-256 해시로 찾는다. 매 요청 계정 상태와 권한을 다시 읽는다. 브라우저가 자동으로 붙이는 자격 증명이 없어 이 앱만 CSRF 토큰을 쓰지 않고, `Origin`이 있으면 우리 출처만 받는다. 세션 쿠키는 읽지 않는다(nginx가 지운다).
- **소유권 쿼리:** `findByIdAndOwnerUserId`처럼 소유자 조건을 쿼리에 포함. 조회 후 메모리 필터 금지.
- **Markdown 렌더링:** 원시 HTML 끈 렌더러 + 허용 목록 정화, 링크에 안전한 `rel`. 정화 안 된 문자열을 `dangerouslySetInnerHTML`에 넣지 않는다. 투자 논리 뷰어·추가 리포트 뷰어(별개 화면, 목차·표지 레이아웃 컴포넌트만 공유)·초안 미리보기·커뮤니티가 같은 Markdown 렌더러 컴포넌트를 쓴다. 제목 anchor는 서버가 준 `sec-N`만 쓰고 사용자 텍스트로 id를 만들지 않는다(DOM clobbering 방지). 목차·읽기 시간(한글 기준 분당 약 500자)은 백엔드 common `domain`의 순수 함수로 계산하고 프런트는 받은 값을 표시한다. 인쇄는 `@media print` CSS.
- **서버:** 서버 최소 권한, HTTPS·CSP·보안 헤더, 마이그레이션 계정과 런타임 계정 분리, 외부 호출은 시세 제공자 승인 목록만, 서버 측 링크 fetch 미리보기 없음, 의존성 취약점 점검.

## 11. 어댑터 인터페이스

```java
interface MarketDataAdapter {
    MarketDataCapabilities capabilities();
    PriceResult getPrices(Set<InstrumentRef> instruments, Instant valuationAt, PricePolicy policy);
    FxResult getFxRates(Set<Currency> quoteCurrencies, Currency base /* KRW */, Instant valuationAt);
    InstrumentMasterPage listInstruments(String market, String pageCursor);
    List<DailyClose> getDailyCloses(InstrumentRef instrument, LocalDate from, LocalDate to); // M9
}
```

- **MarketDataCapabilities:** providerCode, mode(MOCK/LIVE), supportedMarkets, supportsFx, supportedPriceTypes, rateLimitPolicy. 모르면 false/미확인.
- **PriceResult:** items[](instrumentId, price, currency, priceType, asOf), missing[](instrumentId, reason), providerWarnings[]. 일부 실패는 예외가 아니라 `missing`으로 돌려준다.
- **FxResult:** items[](quoteCurrency, rate = 1 quote의 KRW 값, asOf), missing[].
- **InstrumentMasterPage:** items[](providerInstrumentId, mic, symbol, name, currency, assetType, isin?), nextCursor.
- **DailyClose(M9):** tradeDate(그 시장의 거래일), open·high·low(없을 수 있음)·close, currency. 수정주가를 쓰지 않는다(원장의 수량이 그날 기준이므로). 지원하지 않는 시장은 빈 목록. 오늘 장중 값이 섞여 올 수 있으므로 저장하는 쪽(`DailyCloseSynchronizer`)이 시장별 마감 시각(XKRX 15:30 Asia/Seoul, XNAS·XNYS 16:00 America/New_York)에 30분을 더한 시각이 지난 날짜만 남긴다.
- 요청에 사용자 ID·계좌·수량을 넣지 않는다(INV-11). 실연동 없는 제공자 → `501 PROVIDER_NOT_IMPLEMENTED`(가짜 성공 금지, CORE 13).

## 12. 배치·트랜잭션 구현

### 12.1 작업 구조·스케줄

**구조:** JobRequest → JobTask(종목 묶음·포트폴리오·사용자별) → 시도(`job_task_attempt`). 대상은 생성 시 고정, 실행 시 상태 재검사.

**Spring Batch 사용 기준 (DB 9장):**
- `SPRING_BATCH` 작업(PRICE_SYNC, INSTRUMENT_SYNC, REPORT_STORAGE_GC, ACCOUNT_DELETION, HOUSEKEEPING, 관리자 수동 실행, 대량 재계산·라벨): task 하나 = JobInstance 하나. identifying 파라미터는 불변 `taskId`(문자열) 하나, 나머지(`jobType`, `dryRun`)는 non-identifying. 실패 재시작은 같은 `taskId`로 다시 실행 → 같은 JobInstance에 새 JobExecution. `RunIdIncrementer`·`run.id`는 쓰지 않는다(재시작이 새 인스턴스가 됨).
- `LIGHTWEIGHT` 작업(화면 PRICE_REFRESH, 단건 재계산): Spring Batch 없이 워커 스레드가 task를 claim해서 처리하고 결과를 `job_task_attempt`에 남긴다. 재시작 대신 새 요청.
- **JobRepository는 JDBC로 명시:** Spring Batch 6의 기본은 메타데이터를 저장하지 않는 resourceless 저장소다. 재시작·이력이 필요하므로 JDBC 저장소(Boot `spring-boot-batch-jdbc` 모듈 또는 `@EnableJdbcJobRepository`)를 쓰고, 부트스트랩 때 실제로 `BATCH_*`에 행이 쌓이는지 테스트한다.
- **기동 시 자동 실행 끔:** `spring.batch.job.enabled=false`. 작업은 워커가 큐에서 claim한 뒤 `JobOperator`로 시작한다. api·admin 프로세스는 Job을 실행하지 않는다.
- **실행 흐름:** 큐 claim(짧은 트랜잭션, 커밋) → `JobOperator.start(job, {taskId})` → 생성된 JobExecution ID를 `job_task_attempt.batch_job_execution_id`에 기록 → 완료 시 `BatchStatus`를 job_task·job_request 상태로 매핑. 큐 행 잠금을 잡은 채로 Job을 실행하지 않는다.
- **중지·복구:** STOP은 `JobOperator.stop`(협력적). 워커가 죽어 STARTED로 남은 실행은 `JobOperator.recover`로 정리한 뒤 재시작한다(메타데이터 직접 SQL 수정 금지). 판단이 안 서면 `RECOVERY_REQUIRED`.

- PRICE_SYNC가 가격을 발행하면 영향받는 포트폴리오의 PORTFOLIO_RECALCULATE와 BADGE_REBUILD 요청을 **같은 DB 트랜잭션**에 저장(DB 작업 테이블이 신뢰 전달 수단, 메모리 이벤트만 쓰지 않음).
- 거래 입력·정정·삭제, 배정 변경, 계획 발행 트랜잭션도 같은 트랜잭션에 재계산 요청을 저장한다. 같은 포트폴리오의 미시작 재계산은 하나로 합친다.

**스케줄 `DAILY_PRICE_SYNC_KST`:** 23:59:00 `Asia/Seoul`(cron `0 59 23 * * *`). 중복 방지 키 `(scheduleId, scheduledForInstant)`, 최초 요청의 설정 버전 보존. 재시작 시 누락 탐지·자동 보충 48시간. **`DAILY_INSTRUMENT_SYNC`:** 하루 1회(기본 07:30 KST). **`DAILY_REPORT_STORAGE_GC`:** 하루 1회(기본 04:00 KST). **`DAILY_HOUSEKEEPING`:** 하루 1회(기본 04:30 KST). 단계: `holding_current` 대 원장 검증·재생성(12.2) → 끝난 작업 정리(DB 9.1 보관 기간) → 만료 `idempotency_record`·`verification_token` 삭제 → 끊긴 `user_session_activity` 정리. **ACCOUNT_DELETION**은 스케줄이 아니라 탈퇴 요청마다 1건(trigger_source SYSTEM), 실패하면 재시작.

**`DAILY_CLOSE_SYNC_KST`(M9):** 08:00 `Asia/Seoul`(미국 장 마감 뒤, 서머타임이 아닐 때 06:00). 같은 작업을 국내 장 마감 뒤에도 돌린다(`DAILY_CLOSE_SYNC_KR_KST`, 16:10): 국장만 볼 때 당일 값이 나오게 하려는 것이다. `SPRING_BATCH`, 시스템 task 하나. 대상은 PRICE_SYNC와 같다. 종목마다 `getDailyCloses`를 한 번 부른다: 저장된 것이 없으면 800일 전부터, 있으면 마지막 저장일 7일 전부터(정정 반영). `daily_close`에 (종목, 거래일)로 덮어쓴다. 종목 하나의 실패는 세고 계속하며, 인증 실패·한도 초과는 멈춘다. 관리자 수동 실행 가능. 재계산을 요청하지 않는다(수익률은 조회할 때 계산).

**수익률 계산(M9):** `PortfolioReturnsService`가 조회 때 DB만 읽어 계산한다(제공자를 부르지 않는다, 결과를 저장하지 않는다). 입력: 배정 이력(`portfolio_allocation`의 valid_from·valid_to), 원장 현재 리비전(거래일 기준 누적), `daily_close`, 지금 환율(`fx_current`). 계산식은 domain의 `ReturnSeries`(SPEC 9장). 시장 선택은 종목의 MIC로 가른다(`XKRX` 국장, `XNAS`·`XNYS` 미장). 그리는 마지막 날은 `MarketClose`가 정한다: 종합·미장은 미국 장 마감 30분 뒤가 지난 날짜, 국장은 국내 장 마감 30분 뒤가 지난 날짜. 하루의 끝은 서비스 시간대(Asia/Seoul)의 자정이다. 거래를 지나간 날짜로 고치면 그래프도 바뀐다(고정 입력 평가가 아니다).

**PRICE_SYNC 대상:** 활성 계좌 보유 종목 ∪ 발행·초안 목표 종목(중복 제거). **PRICE_REFRESH 대상:** 요청 범위(대시보드=사용자 전체, 계좌·포트폴리오=해당 범위, INSTRUMENT=거래 입력에서 고른 종목 하나) 종목 중 60초 캐시가 지난 것. 종목을 제공자 한도에 맞는 묶음(task)으로 나눈다. 필요한 통화의 환율도 함께.

**설정값:** maxAttempts 3, connect/response timeout 5초/30초, 묶음 크기는 제공자 한도에서 계산. 요청마다 설정 버전·파라미터 사본 저장. 운영자 변경 UI는 어드민 문서 A6.

**JobRequest 상태:** QUEUED, RUNNING, SUCCEEDED, PARTIAL_FAILED, FAILED, STOP_REQUESTED, STOPPED, CANCELLED, RECOVERY_REQUIRED. BatchStatus와 명시적 매핑. 대상 0 → 수동은 422, 스케줄은 CANCELLED + `NO_ELIGIBLE_TARGETS`. 중지는 협력적(롤백 없음), 미시작 취소와 구분.

### 12.2 원장·시세 반영

- **거래 입력:** 소유 확인 → 계좌 행 잠금 → 새 리비전 저장 → 슬롯 생성(첫 거래면) → `holding_current` 재계산(해당 슬롯) → 음수면 롤백 422 → `ledger_generation` 증가 → 재계산 요청. 모두 한 트랜잭션.
- **보유 캐시 검증:** HOUSEKEEPING 작업이 야간에 `holding_current`와 원장 합계를 비교하고, 다르면 원장으로 다시 만들고 `ledger_cache_mismatch_total`을 올린다.
- **가격 반영:** 묶음별로 받은 가격을 `price_snapshot`에 넣고 `price_current`를 `generation` 비교로만 전진. 누락 종목은 `last_failure_at`만 갱신(가격 유지). 환율도 같은 방식(`fx_snapshot`·`fx_current`).

### 12.3 동시성·오류

**동시성:** 큐 claim은 짧은 트랜잭션(`SELECT … FOR UPDATE SKIP LOCKED`). PRICE_SYNC는 `resource_lease('PRICE_SYNC', GLOBAL)`로 동시에 하나만. 화면 갱신은 종목 단위 single-flight(`price_fetch_inflight`)로 겹침을 막는다. lease 120초·heartbeat 30초, 재획득마다 fencingToken 증가, 최종 반영 시 확인. lease는 Spring Batch의 실행 상태와 별개(같은 Job이 두 워커에서 동시에 도는 것을 막는 업무 잠금).

**오류:** timeout·5xx → 제한된 지수 백오프(1초·2초 + 0~20% jitter) / 429 → Retry-After 준수 / 운영자 키 인증 실패 → 재시도 없이 FAILED + 운영 알림 / 미확인 종목 → missing, 매핑 격리 / 영구 입력 오류 → 재시도 금지 / lease 상실 → 반영 금지. 로그에 키·토큰·금융 payload 금지.

### 12.4 도메인 트랜잭션

- **배정·이동:** 소유 확인 → 계좌 → 포트폴리오(ID 순) → 슬롯·배정 행 잠금(`SELECT … FOR UPDATE`) → 기존 배정·남은 수량 확인(전량과 일부는 배타, 일부 합계 ≤ 보유 아니면 `422 ALLOCATION_EXCEEDED`) → 있으면 명시적 이동인지 확인 → 이전 `validTo` + 새 배정 → 같은 트랜잭션에 평가 요청 저장 → 고유 제약 위반은 `409 ALLOCATION_CONFLICT`.
- **거래와 일부 배정:** 거래 트랜잭션이 보유를 다시 계산한 뒤 `AllocationShares`가 줄어든 슬롯마다 사용자가 고른 만큼 배정을 줄이고(이전 배정 종료 + 남은 수량으로 새 배정) 합계 ≤ 보유를 확인한다. 하나라도 어긋나면 거래까지 되돌린다(ADR 0022).
- **매수·입금을 바로 담기:** `LedgerService.record`가 계좌 → 관련 포트폴리오(ID 순)를 먼저 잠그고, 거래를 기록한 뒤 같은 트랜잭션에서 `AllocationShares.addPurchase`로 몫을 맞춘다(ADR 0023).
- **수익률:** 담은 단가는 `portfolio_allocation.average_cost`에 두고, 거래와 배정이 바뀌는 트랜잭션에서 맞춘다. 수익률은 `PortfolioReturns`가 읽을 때 계산하며 스냅샷·입력 해시에는 넣지 않는다(ADR 0024).
- **평가 스냅샷 저장 항목:** `ownerUserId, portfolioId, valuationAt, allocationIds, planVersionId, ledgerRevisionWatermarks(계좌별 ledger_generation), priceSnapshotIds, fxSnapshotIds, calculationVersion, inputHash, generatedAt, priceAsOfMin/Max, 상태`. 작업 시작 시 입력 고정. 최신 포인터 갱신은 원장·가격 generation·계획·배정 버전의 원자적 비교(오래된 작업이 덮어쓰기 금지).
- 모의 시세는 fixture + 주입 `Clock`으로 결정적.

## 13. 어드민 구현 → `../admin/KHARMINE_CODE_ARCHITECTURE.md`

## 14. AI 연결 (`mcp` 앱, ADR 0031·0032)

- **구성:** `com.kharmine.mcp`의 `security`(키 인증·사용자별 분당 60회), `protocol`(JSON-RPC·버전), `tools`(도구 정의·인자 읽기), `authoring`(가상 계좌 만들기, 현재가 거래), `scope`(실물 차단). 키 서비스 `AiAccessKeyService`는 관리 API(core)와 인증(mcp)이 함께 쓰므로 common에 있다. 수량 계산은 common `domain`의 `WeightedPurchase`.
- **프로토콜:** `POST /mcp` 하나, 요청마다 JSON 하나로 답한다. MCP `2026-07-28`(`_meta`와 `MCP-Protocol-Version`·`Mcp-Method`·`Mcp-Name` 헤더 검사, `server/discover`)과 `initialize`를 쓰는 `2025-11-25`·`2025-06-18`을 받는다. 스트림·세션·GET은 없다. 본문은 512KB까지.
- **도구 27개:** 종목 `search_instruments` / 계좌 `list_accounts`·`create_virtual_account`·`update_virtual_account`·`delete_virtual_account` / 자산 `list_assets` / 거래 `list_transactions`·`record_transaction`·`update_transaction`·`delete_transaction` / 포트폴리오 `list_portfolios`·`get_portfolio`·`create_portfolio`·`update_portfolio`·`archive_portfolio`·`delete_portfolio` / 배정 `allocate_assets`·`change_allocation`·`remove_allocation` / 계획 `get_portfolio_plan`·`save_plan_draft` / 리포트 `list_reports`·`get_report`·`create_report`·`update_report`·`save_report_draft`·`delete_report`. 업무 오류는 `isError` 결과로 돌려줘 AI가 고칠 수 있게 하고, 모르는 인자는 거부한다. 덮어쓰거나 지우는 도구는 `destructiveHint`를 단다. 도구를 늘리는 것은 AI의 권한을 늘리는 일이므로 SPEC 11.1을 먼저 고친다.
- **실물 차단(INV-23):** 도구는 계좌·거래·자산·배정·포트폴리오·리포트를 `VirtualScope`로만 찾는다. 없는 것, 남의 것, 실물인 것은 같은 문장으로 답한다. 계좌의 구분은 바뀌지 않으므로 잠그지 않고 보고, 포트폴리오는 바뀌므로 쓰기 트랜잭션에서 사용자 → 계좌 → 포트폴리오 순서로 잠근 뒤 다시 본다. 실물 배정도 포트폴리오를 먼저 잠그므로 그 사이에 끼어들 수 없다.
- **쓰기:** core와 같은 유스케이스를 부른다. 계좌·원장·포트폴리오·배정은 한 트랜잭션이고, 요청 키는 `Idempotency`(메서드 `MCP`)로 24시간 기억한다. 초안 저장은 `draftVersion`이 다르면 거부한다.
- **가격:** 저장된 최신 값만 읽는다. 쓰기에 필요한 가격이 없으면 트랜잭션을 되돌리고 종목별 갱신을 큐에 넣는다. 읽기에서 오래됐으면 그 계좌·포트폴리오의 갱신을 큐에 넣고 저장된 값으로 답한다.
- **로그:** 인자와 응답을 적지 않는다. 예상하지 못한 오류는 예외 종류와 위치만 남긴다.
- **환경:** `APP_PUBLIC_ORIGIN`과 DB만 받는다. 리포트 저장소·시세 키는 주지 않는다.
