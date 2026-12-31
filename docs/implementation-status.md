# 구현 진행표

상태: `NOT_STARTED`, `IN_PROGRESS`, `IMPLEMENTED_MOCK`, `IMPLEMENTED`, `BLOCKED_EXTERNAL`, `DEFERRED`.
TODO 메서드·무조건 성공 API·가짜 CRUD·화면만 있는 기능은 `IMPLEMENTED`가 아니다. 실행 결과는 [`test-results.md`](test-results.md).

최종 갱신: 2026-12-22 (M5 구현. 필수 AT 44, 52, 61, 62, 브랜치 `m5-admin`)

## M0 저장소

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| M0-01 저장소 구조: backend 모듈 5개, 의존 방향 `core\|admin\|worker\|mcp → common` | IMPLEMENTED | `backend/settings.gradle.kts`, `backend/build.gradle.kts`(`verifyModuleDependencies`) | `./gradlew check`에 포함 | – |
| M0-02 common 계층 규칙(domain ← application ← persistence·integrations), 외부 SDK는 integrations만, domain에 float/double 금지 | IMPLEMENTED | `backend/common/src/test/.../architecture/ArchitectureTest.java` | `ArchitectureTest`(6) | persistence·integrations에 아직 클래스가 없어 해당 규칙은 빈 대상에 대해 통과한다. M2부터 실제로 걸린다 |
| M0-03 버전 고정(Boot BOM 4.2.1, 동적 버전 금지, 프런트 정확한 버전 + lockfile) | IMPLEMENTED | `backend/build.gradle.kts`, `frontend/package.json`, `docs/dependencies.md` | 빌드 시 `failOnDynamicVersions` | 컨테이너 이미지는 태그 고정(다이제스트 고정 안 함) |
| M0-04 Flyway 빈 DB 마이그레이션(Spring Session 4.2.0, Spring Batch 6.1.1 공식 스키마 + 권장 인덱스 2개) | IMPLEMENTED | `backend/common/src/main/resources/db/migration/V0001~V0004` | `EmptyDatabaseMigrationIT`, `MigrateProfileIT`, Compose migrate 종료 코드 0 | 업무 테이블 없음(M1·M2). 직전 버전 업그레이드 테스트는 이전 버전이 생기는 M1부터. ADR 0001·0004 |
| M0-05 Decimal 규약(18자리 HALF_EVEN, 컬럼 scale) | IMPLEMENTED | `common/.../domain/numeric/DecimalPolicy.java` | `DecimalPolicyTest`(5) | 실제 금액 계산은 M2·M3 |
| M0-06 시간 규약(주입 Clock, UTC JVM·JDBC) | IMPLEMENTED | `common/.../application/time/ClockConfiguration.java`, `UtcTimeZoneGuard.java`, `kharmine-common.yml` | `EmptyDatabaseMigrationIT`(세션 시간대), Gradle 테스트 JVM `-Duser.timezone=UTC` | `Instant.now()` 직접 호출 금지는 아직 자동 검사 없음(M1에서 ArchUnit 규칙 추가 예정) |
| M0-07 오류 경계(응답 봉투, requestId, 프레임워크 메시지 비노출) | IMPLEMENTED | `core/.../api/*`, `core/.../web/*`, `common/.../domain/error/*` | `ApiBoundaryIT` | 400·500용 코드 `INVALID_REQUEST`·`INTERNAL_ERROR`는 잠정(ADR 0005, 확인 필요) |
| M0-08 인증 경계(api·admin 기본 거부, CSRF 유지, 기본 사용자 없음) | IMPLEMENTED | `core/.../security/SecurityConfiguration.java`, `admin/.../security/AdminSecurityConfiguration.java` | `ApiBoundaryIT`(5), `AdminBoundaryIT`(3) | 로그인·세션 회전·`GET /csrf-token`·권한은 M1. 지금은 누구도 로그인할 수 없다 |
| M0-09 core(api) 골격: `ddl-auto=validate`, 시작 시 Flyway 안 돌림, migrate 프로필 | IMPLEMENTED | `backend/core/**` | `ApiBoundaryIT`, `MigrateProfileIT` | 업무 엔드포인트 없음 |
| M0-10 worker 골격: Spring Batch JDBC JobRepository, 자동 실행 끔, 공개 API 없음 | IMPLEMENTED | `backend/worker/**` | `BatchJdbcJobRepositoryIT`(BATCH_*에 행 기록, identifying 파라미터는 taskId만, 같은 taskId 재실행 거부) | 큐 claim·스케줄러·실제 Job 없음(M2). 테스트의 Job은 테스트 전용 |
| M0-11 admin 골격(별도 프로세스, common에만 의존) | IMPLEMENTED | `backend/admin/**` | `AdminBoundaryIT` | 화면·로그인 없음(M1·M5). core와 세션 설정 일치 검사(불일치 시 시작 실패)는 M1. ADR 0006 |
| M0-12 web 골격(React 19, Router, TanStack Query, API 클라이언트) | IMPLEMENTED | `frontend/src/**` | `client.test.ts`(4), `App.test.tsx`(2) | 화면은 시작 페이지·404뿐. Playwright E2E는 M1부터 |
| M0-13 Compose(mysql, migrate, api, admin, worker, mcp, web, objectstore), 포트 localhost 바인딩, DB 계정 분리 | IMPLEMENTED | `compose.yaml`, `backend/Dockerfile`, `frontend/Dockerfile`, `frontend/nginx.conf`, `docker/mysql/init/` | `./scripts/dev/verify.sh --compose`(9개 항목), 런타임 계정 DDL 거부 수동 확인 | mailpit·objectstore는 떠 있기만 하고 아직 쓰는 코드가 없다(M1 메일, M3 리포트) |
| M0-14 스크립트 | IMPLEMENTED | `scripts/dev/dev-init.sh`, `verify.sh`, `reset-dev-data.sh`, `bootstrap-dev-user.sh` | dev-init 2회 실행(두 번째는 .env 유지) 수동 확인, verify 전체 실행 | `bootstrap-dev-user.sh`는 M1에서 구현(대화형 부분은 `미실행`). `reset-dev-data.sh`는 실행해 보지 않았다(`미실행`: 데이터 삭제 스크립트) |
| M0-15 시세 어댑터 인터페이스(ARCH 11장) | IMPLEMENTED_MOCK | `common/.../domain/marketdata/*`, `integrations/marketdata/mock/MockMarketDataAdapter.java` | `MarketDataAcceptanceIT` | 실제 제공자(LS_SEC)는 M7 |
| M0-16 로컬 S3 호환 서버 선정 | IMPLEMENTED | `compose.yaml`(objectstore), ADR 0002 | curl SigV4 수동 확인(조건부 쓰기 412, 체크섬 400, 버전 관리) | AWS SDK for Java로는 `미실행`(M3) |
| 리포트 본문용 실제 S3 버킷(dev, DB 6.1) | IN_PROGRESS | `scripts/ops/aws/create-report-bucket.sh` → `kharmine-reports-dev-167684846858`(ap-northeast-2) | 2026-12-22 AWS CLI 수동 확인: 버전 관리 Enabled, 퍼블릭 차단 4개 true, 조건부 쓰기 재PUT `PreconditionFailed`, http 403, 익명 403 | 암호화는 SSE-S3(최소 기준). SSE-KMS 키, api·worker용 IAM 역할(ARCH 5.1 권한 최소화)은 아직 없음. 루트 자격 증명으로 만들었음. 앱 코드는 M3 |
| 로컬 데모 데이터 자동 적재(seed) | IMPLEMENTED | `backend/core/.../seed/*`, `application-seed.yml`, `compose.yaml`(seed 서비스: migrate → seed → api·admin·worker), `scripts/dev/verify.sh` | `SeedRunnerTest`, `SeedProfileIT`, `NoSeedOutsideProfileIT`, 빈 스택에서 README 순서대로 실행(2026-12-22) | – |
| M0-17 문서: ADR, 진행표, 의존성 근거, README | IMPLEMENTED | `docs/**`, `README.md` | – | M6에서 `openapi.yaml`·`query-plans.md`·`threat-model.md` 추가 |
| CI(호스팅) | DEFERRED | – | – | CI 플랫폼 미정. `scripts/dev/verify.sh`가 단일 진입점(ADR 0006) |

## M1 인증·소유권 (+어드민 IAM)

필수 AT: 코어 01~05, 09 / 어드민 06~08, 10, 52~53. 실행 결과는 [`test-results.md`](test-results.md).

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| AUTH-01 계정 만들기(관리자가 이메일·닉네임으로, 가입 화면 없음. ADR 0036) | IMPLEMENTED | `AccountProvisioningService`, `IamAdminService.createUser`, `UserAdminController` | `AuthAcceptanceIT`(AT-01), `AuthRulesIT`, `AdminAccountCreationIT`(AT-119) | 2026-12-30에 공개 가입을 없앴다 |
| AUTH-02 첫 비밀번호는 일회용 링크로(24시간, 일회용, 해시 저장. ADR 0036) | IMPLEMENTED | `AccountProvisioningService`, `PasswordResetService`, `PasswordController.java` | `AuthAcceptanceIT`(AT-01·02·09), `AuthRulesIT` | 이메일 확인과 메일 발송은 없앴다. 이메일은 로그인 ID일 뿐이다 |
| AUTH-03 서버 세션 로그인·로그아웃, 세션 회전, CSRF | IMPLEMENTED | `AuthenticationService`, `common/.../security/SessionLogin.java`, `core/.../api/auth/SessionController.java`, `CsrfController.java`, `core/.../security/SecurityConfiguration.java` | AT-02, AT-03, AT-04, `AuthRulesIT`(요청 제한·절대 만료) | 요청 제한은 프로세스 메모리(ARCH D-01). 재시작하면 초기화된다 |
| AUTH-04 잊은 비밀번호는 관리자가 새 링크 발급(24시간, 일회용, 전 세션 폐기. ADR 0036) | IMPLEMENTED | `PasswordResetService`, `IamAdminService.issuePasswordLink`, `PasswordController.java` | `AuthAcceptanceIT`(AT-09), `AdminAccountCreationIT`(AT-120) | 스스로 되찾을 수 없다. 관리자가 필요하다 |
| AUTH-05 본인 세션 조회·개별 종료·다른 세션 전체 종료 | IMPLEMENTED | `SessionService`, `persistence/identity/JdbcSessionStore.java`, `MeController.java`, Flyway V0008 | AT-05, `AuthRulesIT`(세션 목록·종료) | 끊긴 `user_session_activity` 정리는 HOUSEKEEPING(M2) |
| AUTH-06 정지 계정은 다음 요청부터 거부(매 요청 상태 확인) | IMPLEMENTED | `common/.../security/AccountStateFilter.java`, `AccountService.currentAccount` | AT-10(api·admin), `AuthRulesIT`(세션이 살아 있어도 거부) | "새 배치·결과 발행 차단" 부분은 배치가 생기는 M2 |
| AUTH-07 탈퇴 요청 | IMPLEMENTED | `WithdrawalService.java`, `JdbcWithdrawalStore.java`, `features/settings/AccountSettingsPage.tsx`, ADR 0015 | AT-60(`WithdrawalAcceptanceIT`), Playwright `settings.spec.ts` | 접수 뒤 취소할 수 없다. 백업에 남은 데이터의 처리 방법은 미정(GATE-08·10) |
| 비밀번호 Argon2id(64 MiB·반복 3·병렬 1), 변경 | IMPLEMENTED | `integrations/crypto/Argon2PasswordHasher.java`, `AccountService.changePassword` | `AuthRulesIT`(해시 형식·변경), `Argon2PasswordHasherTest`(동시 계산 제한) | 동시 계산은 프로세스당 2개(ADR 0016-4) |
| 본인 프로필 `GET/PATCH /me`(If-Match, ETag) | IMPLEMENTED | `MeController.java`, `persistence/identity/JpaUserAccountStore.java` | AT-01, `AuthRulesIT`(428·412·200) | 응답의 "라벨 설정"은 M4 |
| 재인증 `POST /reauthentications`(5분) | IMPLEMENTED | `SessionController.java`, `common/.../security/Reauthentication.java`, admin `/admin/reauthenticate` | `AuthRulesIT`, `AdminAcceptanceIT`, `WithdrawalAcceptanceIT`, Playwright `settings.spec.ts`(계좌 삭제·탈퇴) | – |
| 소유권 공통 정책(타인 자원 404) | IMPLEMENTED | 모든 저장소의 소유자 조건, 복합 FK | AT-01~05, `LeakScanIT`(AT-59) | – |
| 권한 모델(그룹→역할→권한), 기본 역할·그룹 | IMPLEMENTED | Flyway V0009~V0018, `persistence/iam/JdbcIamStore.java`, `domain/iam/Permissions.java` | AT-06(부분), `UpgradeFromPreviousSchemaIT`(기본 데이터 수) | 그룹·역할 편집 화면과 유스케이스는 M5 |
| 그룹 멤버 추가·제거, 정지·해제, 세션 종료(운영자) | IMPLEMENTED | `common/.../application/iam/IamAdminService.java` | AT-07, AT-53, `IamAcceptanceIT` | 작업자는 운영자 계정이고 그룹 멤버는 운영자다(ADR 0039, 아래 "운영자 계정 분리" 행) |
| INV-18 마지막 IAM 관리자 보호 | IMPLEMENTED | `IamAdminService`(`iam_guard` 행 잠금), Flyway V0015 | AT-08(동시 제거 5회 반복, 제거·정지). 잠금을 빼면 테스트가 실패함을 확인 | 2026-12-30부터 운영자 계정만 센다. 회원의 정지·탈퇴는 무관(ADR 0039) |
| 감사 로그(추가만) | IMPLEMENTED | `application/iam/AuditLog.java`, `persistence/iam/JdbcAuditLogStore.java`, `persistence/RuntimeGrantsCallback.java`, Flyway V0016 | `RuntimeGrantsIT`(런타임 계정 UPDATE·DELETE 거부), `IamAcceptanceIT`(내용·비밀값 없음) | 조회 화면은 M5. `trace_id`는 아직 채우지 않는다 |
| Admin 로그인·로그아웃·재인증, 화면별 권한 규칙 | IMPLEMENTED | `backend/admin/**` | AT-52, AT-07, AT-10, `AdminAcceptanceIT`(10) | 운영 화면(M5)이 없어 권한이 있으면 404, 없으면 403. 일회용 제출 토큰·version 숨김 필드는 폼이 생기는 M5 |
| AT-06 ADMIN의 타인 금융 API 거부 | IMPLEMENTED | 권한 레지스트리, 소유자 조건 쿼리(`JdbcLedgerStore`) | `IamAcceptanceIT`, `LedgerAcceptanceIT`(관리자가 남의 계좌·거래 요청 → 404) | – |
| 최초 관리자(로컬, 운영자 계정을 만든다 — ADR 0039) | IMPLEMENTED | `core/.../seed/BootstrapAdminConfiguration.java`, `scripts/dev/bootstrap-dev-user.sh`, `core/.../seed/LocalAdminSeeder.java`(`.env`의 `BOOTSTRAP_ADMIN_*`, ADR 0009) | `SeedProfileIT`(`.env` 값으로 생성·기존 비밀번호 유지·일부만 설정 시 실패·짧은 비밀번호 거부), Compose에서 수동 확인(생성 종료 코드 0, `APP_ENV=prod` 종료 코드 1, 출력에 이메일·비밀번호 없음) | 스크립트의 대화형 입력 부분은 `미실행`(터미널 필요). 운영의 최초 관리자 절차는 Runbook(M5) |
| 로컬 데모 사용자 A·B | IMPLEMENTED | `core/.../seed/DemoUsersSeeder.java`, `compose.yaml`(seed) | `SeedProfileIT`(2회 실행해도 2명, 기본 비밀번호 없음), Compose 로그인 확인 | 빈 계정이다(ADR 0019) |
| 프런트 S01 인증 4종, 로그인 후 틀, S13 설정 | IMPLEMENTED | `frontend/src/features/auth/**`, `features/settings/**`, `app/AppLayout.tsx` | Vitest, Playwright `auth`·`settings` | – |
| Playwright E2E | IMPLEMENTED | `frontend/e2e/*.spec.ts` | 7건: 인증 2, 원장, 포트폴리오, 커뮤니티, 설정, 어드민 | – |
| OpenAPI | IMPLEMENTED | `docs/openapi.yaml`, `core/src/test/.../contract/**` | `OpenApiContractIT`(스펙 표 = 코드 = yaml), 모든 API 통합 테스트가 응답을 yaml로 검증 | 요청 본문은 형태만 적혀 있고 검증하지 않는다. 규칙은 REST_API 문서가 기준 |

## M2 원장·시세

필수 AT: 11~14, 30~43, 54~56, 63~67. 이 중 **AT-40은 M3로 넘겼다**(평가 스냅샷이 M3에 생김). 실행 결과는 [`test-results.md`](test-results.md).

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| 기록용 계좌(만들기·수정·보관·보관 해제·삭제, 활성 20개) | IMPLEMENTED | `common/.../application/ledger/AssetAccountService.java`, `core/.../api/ledger/AccountController.java`, Flyway V0019 | AT-35, AT-05·06(계좌), `LedgerRulesIT` | 보관 시 배정 종료·라벨 재계산, 삭제 시 과거 스냅샷 금액 비우기는 M3·M4. `ACCOUNT_ARCHIVED`는 잠정 코드(ADR 0010) |
| 거래 원장(9개 유형, 정정·삭제 리비전, 미리보기) | IMPLEMENTED | `domain/ledger/LedgerMath.java`, `application/ledger/LedgerService.java`, `persistence/ledger/JdbcLedgerStore.java`, `core/.../api/ledger/TransactionController.java`, Flyway V0024~V0028 | AT-12, 31~34, `LedgerMathTest`(순서 무관 속성 포함), `LedgerRulesIT` | 재계산 요청은 포트폴리오가 생기는 M3부터(`recalculationJobId` null) |
| INV-09 보유 = 원장 합계, 캐시 검증·재생성 | IMPLEMENTED | `LedgerService.verifyAndRebuildHoldings`, Flyway V0025 | AT-12 | 야간 HOUSEKEEPING 작업으로 돌리는 것은 아직 없다(유스케이스만 있음) |
| 멱등키(`Idempotency-Key`) | IMPLEMENTED | `application/support/Idempotency.java`, `persistence/JdbcIdempotencyStore.java`, Flyway V0029 | AT-30, AT-54(동시 6건 → 1건, 다른 내용 409) | 만료 기록 정리는 HOUSEKEEPING(미구현). 재응답에는 변경된 보유 요약이 비어 있다 |
| 거래 목록 keyset 페이지네이션 | IMPLEMENTED | `TransactionController.list`, `ApiSupport`(cursor) | `LedgerRulesIT`(25건을 10건씩, 중간 추가, 다른 필터에 cursor 재사용 400) | – |
| 종목 카탈로그·검색, 종목 마스터 동기화 | IMPLEMENTED_MOCK | `application/marketdata/InstrumentSynchronizer.java`, `worker/.../batch/BatchJobsConfiguration.java`, Flyway V0020~V0023 | `WorkerAcceptanceIT`(동기화 1회·재실행), `LedgerRulesIT`(검색) | 매핑 격리(`instrument_mapping_issue`) 기록은 아직 없다. 실제 제공자는 M7 |
| 자산 조회·평가(계좌별·종목별, 필터 소계와 전체 합계) | IMPLEMENTED_MOCK | `domain/valuation/AssetValuation.java`, `application/marketdata/AssetQueryService.java`, `core/.../api/marketdata/MarketDataController.java` | AT-11, 13, 14, 56, `AssetValuationTest`(USD 1,400,000 등) | 배정 상태 필터·지원하지 않는 종목 제외(AT-79)는 M3 |
| INV-06·07 가격 없음 ≠ 0원 | IMPLEMENTED_MOCK | `AssetValuation`, `PriceFetcher` | AT-37(마지막 가격 + STALE / 처음부터 없으면 총액 없음) | – |
| 화면 시세 갱신(PRICE_REFRESH): 202 접수, 60초 캐시, single-flight, 버튼 30초, 화면 열기 10초 합치기 | IMPLEMENTED_MOCK | `application/marketdata/MarketDataRequestService.java`, `PriceFetcher.java`, `application/jobs/LightweightTaskRunner.java` | AT-63~67, AT-42(임대 만료 인수) | PORTFOLIO 범위는 M3(지금은 400). 요청한 사용자의 포트폴리오 재계산도 M3 |
| D-14 GET·요청 스레드는 제공자를 부르지 않음 | IMPLEMENTED | api 프로세스에 어댑터 빈 없음(`worker/.../WorkerConfiguration.java`에만 있음) | AT-63(컨텍스트에 `MarketDataAdapter` 없음, 조회 뒤 호출 0회) | – |
| INV-11 제공자에 사용자 정보 없음 | IMPLEMENTED_MOCK | `domain/marketdata/InstrumentRef.java`, `PriceTaskParameters.java` | AT-55 | 실제 제공자 요청 형식은 M7에서 다시 확인 |
| INV-10 오래된 작업이 최신 가격을 못 덮음 | IMPLEMENTED_MOCK | `JdbcMarketDataStore.applyPrice`(기준시각 비교) | AT-39 | 평가 포인터(AT-40)는 M3 |
| 작업 큐·임대·복구 | IMPLEMENTED | `application/jobs/JobQueue.java`, `persistence/jobs/JdbcJobQueue.java`, Flyway V0035~V0038 | AT-42(api·worker), `WorkerAcceptanceIT`(3회 만료 → RECOVERY_REQUIRED) | 운영자 재시작·중지·취소는 M5 |
| 매일 전체 시세 갱신(PRICE_SYNC, Spring Batch) | IMPLEMENTED_MOCK | `worker/.../batch/BatchTaskLauncher.java`, `BatchJobsConfiguration.java`, `application/jobs/LeaseStore.java` | AT-36(dry-run 불변), 38(동시 실행 배제), 43(PARTIAL_FAILED) | 가격 발행 뒤 재계산·라벨 요청은 M3·M4. 대상에 "계획 목표 종목"은 M3부터 |
| 스케줄(23:59 KST, 종목 마스터 07:30 KST, 48시간 보충) | IMPLEMENTED | `application/jobs/SchedulePlanner.java`, `persistence/jobs/JdbcScheduleStore.java`, Flyway V0039~V0041, V0046 | AT-41(동시 4회 기동 → 요청 1개, 5일 중단 뒤 2회차만 보충) | 설정 변경 화면은 M5. REPORT_STORAGE_GC·HOUSEKEEPING 스케줄은 아직 없다 |
| 모의 시세 제공자와 장애 시나리오 10종 | IMPLEMENTED_MOCK | `integrations/marketdata/mock/MockMarketDataAdapter.java`, `resources/mock-market-data/fixture.json` | `MarketDataAcceptanceIT`, `WorkerAcceptanceIT` | SLOW_RESPONSE·DELISTED·UNKNOWN은 시나리오는 있으나 전용 인수 테스트 없음 |
| 실연동 없는 제공자는 가짜 성공 금지 | IMPLEMENTED | `WorkerConfiguration.marketDataAdapter` | `WorkerAcceptanceIT`(LS_SEC 설정 시 시작 실패) | LS_SEC 어댑터는 M7 |
| AT-40 이전 평가가 포인터를 후퇴시키지 못함 | IMPLEMENTED | `application/portfolio/PortfolioEvaluator`, `JdbcSnapshotStore.advanceCurrentSnapshot` | `PortfolioAcceptanceIT.at40…` | M3에서 구현 |
| 프런트 S02 대시보드, S03 계좌, S14 계좌 상세·거래 입력·정정, S04 자산, S05 거래내역, 시세 바·데모 배너 | IMPLEMENTED_MOCK | `frontend/src/features/{accounts,assets,transactions}/**`, `shared/MarketBar.tsx`, `shared/format.ts` | Vitest, Playwright `ledger`·`settings` | 시세가 모의 값이다 |

## M3 포트폴리오

브랜치 `m3-portfolio`. 결정은 ADR 0011. 실행 결과는 `docs/test-results.md`의 M3.

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| Flyway V0047~V0066: portfolio, plan version/target/draft, allocation, review, report_object, snapshot 3종, report·tag 6종, GC 스케줄 | IMPLEMENTED | `common/.../db/migration/V0047`~`V0066` | `EmptyDatabaseMigrationIT`, `UpgradeFromPreviousSchemaIT`, 로컬 DB에서 20개 제자리 업그레이드 | 스냅샷 중복 억제는 생성 컬럼 키(ADR 0011-7) |
| PF-01 포트폴리오 생성·조회·이름/설명 수정·보관, 20개 한도 | IMPLEMENTED | `application/portfolio/PortfolioService`, `core/api/portfolio/PortfolioController` | `PortfolioAcceptanceIT`(archiving…, portfolioLimit…) | 한도 초과 코드 `PORTFOLIO_LIMIT_EXCEEDED`는 잠정(ADR 0011-1). 복원 없음(P0) |
| PF-02/03 슬롯 배정·해제·이동(INV-03, 일부 배정은 M7) | IMPLEMENTED | `PortfolioService`(allocate/move/end), `persistence/portfolio/JdbcPortfolioStore`, `V0051`(생성 컬럼 UNIQUE + 복합 FK) | AT-15(동시 5회전), AT-16, AT-17 | – |
| 계좌 보관 → 배정 종료, 해제해도 자동 복구 안 됨 (AT-35 나머지) | IMPLEMENTED | `ledger/AssetAccountService` | `PortfolioAcceptanceIT.archivingAnAccount…` | – |
| PF-04/05 목표 비중·현재/목표/이탈/허용, PF-06/07 목표만·보유만 | IMPLEMENTED | `domain/portfolio/{TargetKey,PlanTargets,PortfolioValuation}`, `PortfolioEvaluator` | `PortfolioValuationTest`(14, 속성 2), AT-19, 20, 22 | – |
| 누락·0·지연·미지원 종목 (SPEC 9장, INV-06·07) | IMPLEMENTED | `PortfolioValuation`, `JdbcSnapshotStore.unsupportedInstruments` | AT-26, 27, 28, 29, 79 | 미지원 표시는 `instrument_mapping_issue.status=UNSUPPORTED`를 읽는다. 그 표시를 만드는 운영자 화면은 M5 |
| PF-10 계좌 필터는 목록만, 분모는 전체 | IMPLEMENTED | `PortfolioController.detail`(`?accountId=`) | AT-21 | – |
| 계획 초안·불변 버전·발행(합계 정확히 100)·복원(초안에 복사) | IMPLEMENTED | `application/portfolio/PlanService` | AT-18, 23, 24 | 버전 비교 화면은 목표 표 나란히 + 이전 본문 보기 수준 |
| 투자 논리 리포트 읽기 모델(목차·목표 표·이전/다음 버전, 시세 없음) | IMPLEMENTED | `PlanService.report`, `domain/report/ReportRules` | AT-68, 69, 70, `ReportRulesTest`(5) | – |
| 평가 스냅샷·입력 고정·포인터 전진(INV-10), 재계산 요청 | IMPLEMENTED | `PortfolioEvaluator`, `RecalculationRequests`, `JdbcSnapshotStore`, `jobs/LightweightTaskRunner` | AT-40(+변이 검사), AT-17 | 화면 값은 저장된 입력으로 즉석 계산(ADR 0011-2). 시세 뒤 요청은 적어도 한 번(ADR 0011-3). 대량 재계산의 Spring Batch 경로는 없다 |
| 과거 재계산은 당시 계획·배정·원장·가격, 자료 없으면 거절 | IMPLEMENTED | `PortfolioEvaluator.recalculateAt`, `LedgerStore.linesAt` | AT-45, AT-58 | 사용자 API 없음. 어드민 수동 실행(M5)이 부른다 |
| 계좌 삭제 → 그 계좌가 든 스냅샷의 금액 비우기 | IMPLEMENTED | `AssetAccountService.delete`, `JdbcSnapshotStore.redactSnapshotsOfAccount` | AT-80 | `USER_WITHDRAWN`(탈퇴)은 AUTH-07과 함께 |
| 점검 기록(수정 불가, 정정 연결) | IMPLEMENTED | `PortfolioHistoryService` | `PortfolioAcceptanceIT.reviewsAreAppendOnly…` | – |
| 추가 리포트: 초안·불변 리비전 rN·당시 계획 기록·보관·삭제·100개 한도 | IMPLEMENTED | `application/report/ReportService`, `persistence/report/JdbcReportStore`, `core/api/portfolio/ReportController` | AT-71, 72, 73, 74 | – |
| 태그: 정규화·리포트당 10·사용자당 200·이름 변경 충돌·삭제 | IMPLEMENTED | `domain/report/TagRules`, `ReportService` | AT-73, 75, `TagRulesTest`(3) | – |
| 리포트 목록: 태그 ALL/ANY·종목·상태·포트폴리오 필터, 3개 정렬, keyset 이전/다음 | IMPLEMENTED | `JdbcReportStore.list`, `ReportController.list` | AT-76(+변이 검사) | – |
| 본문 S3 저장: 조건부 쓰기·SHA-256·PENDING→ATTACHED·해시 검증·503 | IMPLEMENTED_MOCK | `integrations/storage/{S3ReportBodyStore,ReportStorageConfiguration,LocalReportBucket}`, `application/report/ReportObjects` | AT-77(계획·리포트 양쪽, +변이 검사), `S3ReportBodyStoreIT`(5, SeaweedFS 컨테이너) | 실제 AWS 버킷에서의 확인은 운영 전 별도 환경(TEST 6장). api 메모리 캐시(ARCH 5.1, 64MB)는 없다 |
| REPORT_STORAGE_GC: 삭제 30일 뒤·24시간 넘은 PENDING 정리, 매일 04:00 KST | IMPLEMENTED_MOCK | `ReportObjects.collectGarbage`, `worker/batch/BatchJobsConfiguration.reportStorageGcJob`, `V0059`·`V0060` | AT-78, AT-77(PENDING 정리) | 배치 잡 자체(큐→Spring Batch→정리)를 worker 테스트로 돌려 보지는 않았다. 탈퇴 시 정리는 AUTH-07과 함께 |
| 안전 Markdown(AT-25): 원시 HTML·script·iframe·이벤트 핸들러·`javascript:`·외부 이미지 | IMPLEMENTED | `frontend/src/shared/markdown/{SafeMarkdown,outline,ReportLayout}` | `SafeMarkdown.test.tsx`(7), Playwright `portfolio.spec.ts` | 커뮤니티(M4)도 같은 컴포넌트를 쓴다 |
| PORTFOLIO 범위 시세 갱신, 목표만 있는 종목도 시세 대상 | IMPLEMENTED_MOCK | `MarketDataRequestService`, `JdbcMarketDataStore.allHeldInstrumentIds` | `PortfolioAcceptanceIT`(fixture가 PORTFOLIO 범위로 갱신), Compose 확인 | – |
| `/assets?allocationStatus=`, 자산 항목의 배정 정보 (PF-09) | IMPLEMENTED | `AssetQueryService`, `MarketDataController` | AT-16 끝부분 | 자산 화면(S04)의 필터 UI는 없다. 배정 화면(S08)에서 미배정 자산을 본다 |
| 프런트 S06 목록, S07 상세, S08 배정, S09 작성·미리보기·발행, S10 이력·점검, S15 뷰어 | IMPLEMENTED | `frontend/src/features/portfolios/**`, `api/portfolios.ts` | `PortfolioScreens.test.tsx`(5), Playwright `portfolio.spec.ts` | 평가 상세(스냅샷 한 건) 화면은 없다(API는 있음) |
| 프런트 S16 목록, S17 작성, S18 뷰어, S19 전체, S20 태그 관리 | IMPLEMENTED | `frontend/src/features/reports/**`, `api/reports.ts` | `PortfolioScreens.test.tsx`, Playwright `portfolio.spec.ts` | S18의 "이전 리비전과 비교"는 없다(이전·다음 이동만) |
| 로컬 리포트 버킷 준비 | IMPLEMENTED | `core/.../seed/ReportBucketSeeder.java` | `SeedProfileIT` | 데모 계좌·포트폴리오·글은 없앴다(jay 2026-12-28, ADR 0019) |

## M4 커뮤니티

브랜치 `m4-community`. 결정은 ADR 0012. 실행 결과는 `docs/test-results.md`의 M4.

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| Flyway V0067~V0073: community_post, community_comment, community_report, user_block, badge_preference, badge_hidden_instrument, badge_snapshot | IMPLEMENTED | `common/.../db/migration/V0067`~`V0073` | `EmptyDatabaseMigrationIT`, `UpgradeFromPreviousSchemaIT`, 로컬 DB 제자리 업그레이드 | 글·댓글에 `edited_at` 추가(ADR 0012-8) |
| 글·댓글 작성(게시판은 V0087에서 태그로 바뀜), 대댓글 1단계, 검색, 최신순 피드 | IMPLEMENTED | `domain/community/CommunityRules`, `application/community/CommunityService`, `persistence/community/JdbcCommunityStore`, `core/api/community/CommunityController` | `CommunityAcceptanceIT`(feedSearch…), `BadgeRulesTest.communityInputRules` | 정렬은 최신순만(ADR 0012-6) |
| 본인 글·댓글만 수정·삭제, 수정 시각 표시, DELETED 본문 비노출 (AT-46) | IMPLEMENTED | `CommunityService` | AT-46(+변이 검사) | – |
| HIDDEN은 작성자·운영 권한자만 조회, 댓글에도 부모 글 접근 범위 적용 | IMPLEMENTED | `CommunityService.readablePost` | `CommunityAcceptanceIT`(feedSearch…) | 숨기는 동작은 어드민 화면(M5) |
| 커뮤니티 제한: 쓰기만 차단, 삭제·신고·차단 허용 (AT-47) | IMPLEMENTED | `CommunityService.requireNotRestricted` | AT-47 | 제한을 거는 동작은 어드민 화면(M5). 오류 코드는 `FORBIDDEN` + reason(ADR 0012-4) |
| 신고(같은 미처리 신고 중복 금지), 차단(피드 숨김·직접 링크 안내) | IMPLEMENTED | `CommunityService`, `V0069`(생성 컬럼 UNIQUE) | `CommunityAcceptanceIT`(feedSearch…) | 신고 사유 코드는 잠정(ADR 0012-1). 신고 처리는 M5 |
| 쓰기 횟수 제한(글·댓글 분당 5회, 신고·차단 별도) | IMPLEMENTED | `application/community/CommunityRateLimiter` | `CommunityAcceptanceIT`(feedSearch…) | 프로세스 메모리(api 1개 기준) |
| 가명성: 응답에 공개 프로필 ID·닉네임만, 금융 정보 없음 (AT-51) | IMPLEMENTED | `CommunityController`의 응답 형태 | AT-51, AT-59(`LeakScanIT`) | – |
| 라벨: 보유 중·고비중(20%, 분모는 미배정 포함 전체), 본인 입력 기준 문구, 데모 표시 (AT-49·50) | IMPLEMENTED_MOCK | `domain/community/BadgeRules`, `application/community/BadgeService` | AT-49, AT-50, `BadgeRulesTest`(6) | 시세가 모의라 고비중은 항상 "데모"다 |
| 동의(기본 꺼짐)·종목별 숨김·만료·철회·정지·원장 변경 시 숨김 (AT-48, INV-12) | IMPLEMENTED | `BadgeService.visibleBadges`, `BadgeRules.visible`, `persistence/community/JdbcBadgeStore` | AT-48(+변이 검사) | 탈퇴 시 숨김은 AUTH-07과 함께. 유효 기간 36시간은 잠정(ADR 0012-2) |
| BADGE_REBUILD: 거래·계좌 보관/해제/삭제·시세 갱신 뒤 다시 계산 | IMPLEMENTED_MOCK | `BadgeService.requestRebuild*`, `jobs/LightweightTaskRunner`, `worker/batch/BatchJobsConfiguration` | AT-48(거래·보관 뒤 worker 처리) | 대량 재생성의 Spring Batch 경로는 없다(사용자 단위 가벼운 작업만) |
| 안전 Markdown (AT-25): 커뮤니티 글·댓글도 같은 렌더러 | IMPLEMENTED | `frontend/src/shared/markdown/SafeMarkdown.tsx` | `SafeMarkdown.test.tsx`(7), `CommunityScreens.test.tsx`, Playwright `community.spec.ts` | – |
| 프런트 S11 커뮤니티, S12 글 상세·글쓰기·신고, S13 프로필(라벨 공개·차단 목록) | IMPLEMENTED | `frontend/src/features/community/**`, `features/settings/ProfileSettingsPage.tsx`, `api/community.ts` | `CommunityScreens.test.tsx`(3), Playwright `community.spec.ts` | 닉네임 변경 화면·탈퇴 화면은 없다 |
| 화면 디자인 방향 적용(core 증권 포털형·admin 공공기관형, ui/README 2026-12-22) | IMPLEMENTED | `frontend/src/app/{app.css,AppLayout.tsx}`, `shared/Drift.tsx`, `admin/.../templates/admin/layout.html`, `static/admin/assets/admin.css` | `App.test.tsx`(현재 메뉴 표시), `PortfolioScreens.test.tsx`(▲/▼), `AdminAcceptanceIT` | admin 메뉴는 M5에 좌측으로 넣었다가 2026-12-30 상단 펼침 메뉴로 바꿈(ADR 0038). ADR 0013 |
| 상단 종목 검색 → 자산 화면 종목 필터 | IMPLEMENTED | `AppLayout.tsx` `HeaderSearch`, `features/assets/AssetsPage.tsx` | `App.test.tsx`(검색 → 종목 선택 → `instrumentId` 필터) | ADR 0013 7번(2026-12-22 확정) |

## M5 Admin

브랜치 `m5-admin`. 결정은 ADR 0014(잠정 항목 있음). 실행 결과는 `docs/test-results.md`의 M5. 운영 절차는 `docs/operations-runbook.md`.

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| Thymeleaf 공통: 상단바 안의 그룹별 펼침 메뉴와 작업자 메뉴(권한별 노출 = 서버 규칙, ADR 0038), 경로 표시, 재인증(R) 흐름, 일회용 제출 토큰(동시·중복 제출 1회), 버전 충돌(V), 사유, PRG + flash(오류 코드), 404/403 화면, 위험 동작 확인 대화상자, 실행 중 화면 자동 새로고침 | IMPLEMENTED | `admin/web/support/{AdminForms,AdminLayoutAdvice,AdminFormat,AdminErrorAdvice}`, `templates/admin/layout.html`, `static/admin/assets/admin.{css,js}` | `AdminOperationsIT`(중복 토큰·CSRF·재인증), `AdminIamIT`(VERSION_CONFLICT), AT-52 메뉴, `templatesNeverOutputUnescapedText` | 재인증 뒤 폼은 다시 내야 한다(ADR 0014-1) |
| A3 사용자 목록·상세(마스킹, 금융정보 없음), 정지·해제(R), 커뮤니티 제한 설정·해제 | IMPLEMENTED | `UserAdminController`, `application/admin/{AdminDirectory,AdminQueries}`, `persistence/admin/JdbcAdminQueries`, `CommunityModerationService` | `AdminOperationsIT`, AT-10, AT-47(제한 동작은 M4) | 이메일은 전체 일치 검색만(ADR 0014-2) |
| A3 활성 세션(로그인됨/온라인 5분), 관리용 ID로 종료 | IMPLEMENTED | `SessionAdminController`, `JdbcAdminQueries.sessions` | `AdminOperationsIT`(원래 세션 ID 미노출, 종료 후 다음 요청 거부) | – |
| A2 그룹·역할 화면: 생성·이름·역할 일괄 교체·멤버 일괄 교체·삭제, 역할 권한 체크박스(고정 목록), 기본 그룹·역할 보호, 사용 중 삭제 거부 | IMPLEMENTED | `IamController`, `application/iam/{IamManagementService,IamAdminStore}`, `persistence/iam/JdbcIamAdminStore` | `AdminIamIT`(AT-53 화면, 권한 즉시 반영, 보호 규칙, 버전 충돌) | 마지막 관리자 동시 제거(AT-08)는 M1 서비스 테스트. 화면에서 0명 만들기는 공유 DB라 별도 확인 안 함 |
| A5 신고 목록·상세·처리·기각, 글·댓글 숨김·복구(내용 수정 경로 없음, 삭제된 글 복구 불가) | IMPLEMENTED | `CommunityAdminController`, `CommunityModerationService`, `persistence/community/JdbcModerationStore` | `AdminOperationsIT`(AT-46 운영자 부분, XSS 이스케이프) | – |
| A4 감사 로그 화면(필터, keyset) | IMPLEMENTED | `AuditLogController`, `JdbcAdminQueries.auditLogs` | `AdminOperationsIT`(60건 중복·누락 없음) | – |
| A6 작업 목록(PRICE_REFRESH 기본 숨김)·상세(요청 → task → 시도 → JobExecution, 단계는 JobRepository로 읽음) | IMPLEMENTED | `JobsController`, `BatchExecutions`, `application/jobs/{JobAdminService,JobAdminStore}`, `persistence/jobs/JdbcJobAdminStore` | `AdminBatchIT` | – |
| A6 수동 실행(PRICE_SYNC 전체·지정, INSTRUMENT_SYNC, PORTFOLIO_RECALCULATE 현재·지정 시각, BADGE_REBUILD, dry-run 버튼 구분, R·사유, JOB_ALREADY_RUNNING·NO_ELIGIBLE_TARGETS) | IMPLEMENTED_MOCK | `JobAdminService.requestManual`, worker `BatchJobsConfiguration`(재계산·라벨 Batch 작업 추가) | `WorkerAdminOperationsIT`(AT-36 admin 경로, 라벨 재생성), `AdminBatchIT`, Playwright `admin.spec.ts` | 수동 실행 최대 시도는 3 고정(ADR 0014-6) |
| A6 재시작(실패·중단 대상만, AT-44)·중지(협력적)·취소(시작 전), INVALID_JOB_STATE | IMPLEMENTED | `JobAdminService`, `JdbcJobQueue`(재시작 후 시도 수·요청별 최대 시도·STOP_REQUESTED), `BatchTaskLauncher.applyStopRequests`, `WorkerLoops`(2초 중지 확인) | `WorkerAdminOperationsIT`(AT-44 + 키 만료, 실행 중 중지·재시작, 동시 재시작 1회), `AdminBatchIT` | PARTIAL_FAILED 대상은 재시작 대신 새 수동 갱신(ADR 0014-7) |
| A6 스케줄 설정·이력(사용·시각·최대 시도, config_version), 시세 설정(캐시 30~600·버튼 10~300)·이력, batch:run/batch:configure 분리 | IMPLEMENTED | `SchedulesController`, `application/jobs/{ScheduleAdminService,ScheduleAdminStore}`, `SchedulePlanner`(설정 사본을 요청에 고정) | `AdminBatchIT`(분리, 이력, VERSION_CONFLICT, 범위) | 다시 켤 때 꺼진 동안의 회차는 되살리지 않음(ADR 0014-9) |
| A10 시세 현황(제공자·모드·마지막 성공/실패·오늘 건수·대기열·오류 코드·키 인증 실패 알림·누락 회차), 지연·누락 종목, 매핑 실패, 수동 연결·지원 안 함(R·사유·감사) | IMPLEMENTED_MOCK | `MarketDataController`, `application/marketdata/{MarketDataAdminService,MarketDataAdminStore}`, `persistence/marketdata/JdbcMarketDataAdminStore`, `PriceFetcher`(미확인 종목 격리) | AT-61, AT-62(`AdminMarketDataIT`), `WorkerAdminOperationsIT`(격리·중복 없음·dry-run 제외) | 실제 제공자 코드 검증은 M7 |
| 운영 현황 카드(권한별: 시세 키 인증 실패·지연·매핑 실패·실패 작업·진행 중 작업·신고·온라인) | IMPLEMENTED | `AdminHomeController`, `BatchHomeCards`, `MarketDataHomeCards` | AT-52(메뉴·카드 노출) | – |
| 운영 Runbook(A9) | IMPLEMENTED | `docs/operations-runbook.md` | – | 비상 SQL은 실제 운영 DB에서 미실행 |
| 관찰 지표(ARCH 7장) | IMPLEMENTED | `application/ops/Telemetry.java`, `integrations/metrics/MetricsServer.java`, `persistence/jobs/OperationalGauges.java`, Admin 현황 | `WorkerMaintenanceIT`, 스택에서 수동 확인(외부 포트로는 나오지 않음) | 수집 서버·알림은 없다. 이름 일부가 ARCH와 다르다(ADR 0016-10) |
| 장애 테스트: 워커 종료(AT-42)·중복 실행(AT-38, 동시 재시작)·시세 키 만료 | IMPLEMENTED_MOCK | worker | `WorkerAcceptanceIT`(AT-42·38·키 만료), `WorkerAdminOperationsIT`(키 만료 후 재시작, 동시 재시작) | – |
| Admin E2E(정지·그룹 멤버 변경·수동 실행) | IMPLEMENTED | `frontend/e2e/admin.spec.ts` | Playwright 1건(실제 스택) | 재시작은 결정적으로 만들기 어려워 worker 통합 테스트(AT-44)로 확인 |

## M6 P0 인수

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| 필수 AT 전체(01~80, 어드민 포함) | IMPLEMENTED_MOCK | – | AT마다 이름이 붙은 테스트가 있다. 결과는 `docs/test-results.md` | 시세는 모의 값이다 |
| AT-57 운영 시작 차단 | IMPLEMENTED | `application/ops/ProductionReadinessGuard.java` | `ProductionReadinessGuardTest`, 컨테이너를 `APP_ENV=prod`로 실행해 거부 확인 | MFA가 꺼져 있으면 prod로 뜨지 않는다 |
| AT-59 누출 스캔 | IMPLEMENTED | `core/.../LeakScanIT.java`, `scripts/dev/scan.sh` | `LeakScanIT`, git 이력 검사 0건 | – |
| 매일 정리 작업(HOUSEKEEPING) | IMPLEMENTED | `HousekeepingService.java`, Flyway V0075·V0076 | `WorkerMaintenanceIT` | – |
| 의존성·비밀값 검사 | IMPLEMENTED | `scripts/dev/scan.sh`, `scripts/dev/verify.sh` | 0건, 나쁜 입력을 잡는지 대조 확인 | OS 이미지에 수정본 없는 취약점이 남아 있다(`docs/dependencies.md`). 라이선스 검토는 안 함(GATE-12) |
| 쿼리 검토(DB 11장) | IMPLEMENTED | `docs/query-plans.md`, Flyway V0077·V0078 | 거래 100만 건에서 `EXPLAIN ANALYZE` | 거래 목록 정렬과 글 검색은 데이터가 늘면 느려진다 |
| 성능 목표(ARCH 7장) | IMPLEMENTED_MOCK | `scripts/dev/perf/**` | 동시 20명, 합계 4 vCPU. 결과는 `docs/test-results.md` | 로컬 컴퓨터의 컨테이너 기준이다. 운영 환경에서는 재지 않았다 |
| 위협 모델 | IMPLEMENTED | `docs/threat-model.md` | – | 외부 침투 테스트는 하지 않았다 |
| README만으로 재현 | IMPLEMENTED | `README.md` | 새로 clone한 폴더와 빈 볼륨에서 스택 기동과 E2E | 같은 컴퓨터라 Docker 이미지·빌드 캐시는 남아 있었다. 다른 컴퓨터에서는 미실행 |

## 출시 게이트 (SPEC 24장)

**승인된 게이트는 없다.** 아래는 모두 사람의 결정이나 외부 확인이 필요하다. `PRODUCTION_READINESS_APPROVED`는 전부 끝난 뒤에만 켠다.

| 게이트 | 상태 | 남은 것 |
|---|---|---|
| 01 규정 | BLOCKED_EXTERNAL | 법률 검토 |
| 02 시세 제공자 약관 | BLOCKED_EXTERNAL | 운영자 키로 받은 시세를 다른 사용자에게 보여 줘도 되는지 제공자 확인 |
| 03 시장·종목 범위 | BLOCKED_EXTERNAL | 범위 결정 |
| 04 입력 데이터 안내·면책 | BLOCKED_EXTERNAL | 문구 승인 |
| 05 시세·환율 재배포·표시 | BLOCKED_EXTERNAL | 02와 함께 |
| 06 현금·기업행사 입력 규칙 | BLOCKED_EXTERNAL | 규칙 승인. 기업행사 자동 처리는 없다 |
| 07 거래 정정·이력 보존 | BLOCKED_EXTERNAL | 리비전 보존은 구현됨. 보존 기간 승인 |
| 08 개인정보 보유·삭제 | BLOCKED_EXTERNAL | 탈퇴 삭제는 구현됨(ADR 0015). 보유 기간·백업 처리 승인 |
| 09 관리자 MFA·비밀값 | BLOCKED_EXTERNAL | MFA는 구현됨(ADR 0018). 운영 비밀 저장소 결정 |
| 10 백업·장애 책임 | BLOCKED_EXTERNAL | 백업 방식·담당 결정, 복구 연습 |
| 11 커뮤니티 신고·사칭·라벨 오인 | BLOCKED_EXTERNAL | 신고·숨김은 구현됨. 운영 기준 승인 |
| 12 의존성·취약점·라이선스 | BLOCKED_EXTERNAL | 앱 의존성 취약점 0건. OS 이미지와 라이선스 검토 |

## 알려진 빈틈

- 감사 로그의 `trace_id`를 채우지 않는다.
- `Instant.now()` 직접 호출을 막는 ArchUnit 규칙이 없다.
- 리포트 저장소 정리(REPORT_STORAGE_GC)를 worker 배치로 끝까지 돌리는 테스트가 없다.
- 모의 시세 시나리오 중 SLOW_RESPONSE·DELISTED·UNKNOWN은 전용 테스트가 없다.
- 평가 이력(스냅샷) 상세 화면이 없다(API는 있음).

## 확인이 필요한 결정

- ADR 0004: 프레임워크 공식 스키마를 한 파일에 그대로 둔 것("DDL 하나씩" 규칙의 예외).
- ADR 0005: 잠정 오류 코드 `INVALID_REQUEST`, `INTERNAL_ERROR`. 확정되면 REST_API 3장 표에 추가.
- ADR 0006: M0 범위(admin 골격 포함, 마이그레이션 범위, CI, Playwright, 브랜치).
- ADR 0007: 인증 동작의 빈칸(이미 가입된 이메일 응답, 상태 안내 코드, 토큰 위치, 비밀번호 변경 시 세션 등)과 잠정 오류 코드 4개.
- ADR 0008: PK를 UUIDv7 + BINARY(16) 표준 순서로 저장(문서의 `UUID_TO_BIN(uuid, 1)` 표기와 다름).
- ADR 0010: M2 결정 중 잠정 코드 `ACCOUNT_ARCHIVED`, ADJUSTMENT의 의미(차이 기록), 음수가 되는 정정·삭제 거부.
- ADR 0011: M3 결정 중 잠정 코드 `PORTFOLIO_LIMIT_EXCEEDED`, 상세 화면의 평가를 저장된 입력으로 즉석 계산하는 것, 시세 뒤 재계산 요청의 전달 방식, 계좌 삭제 시 배정 이력 삭제, 변경 사유 오류 코드, 멱등 재응답의 `recalculationRequestId`.
- ADR 0012: M4 결정 중 신고 사유 코드 목록, 라벨 유효 기간 36시간, 원장·계좌 변경 시 다시 계산될 때까지 라벨 숨김, 커뮤니티 제한·남의 글 수정의 오류 코드(`FORBIDDEN` + reason), 신고·차단 횟수 제한 값, 정렬은 최신순만, 차단한 사용자 글의 직접 열람 응답.
- ADR 0014: M5 결정 중 재인증 뒤 재제출, 사용자 검색 방식, 기본 그룹 규칙, 수동 실행 최대 시도 3 고정, 중지 결과 처리, 시세 설정 폼 경로, 관찰 지표 내보내기 보류.
- ADR 0015: 탈퇴 삭제 범위의 세부(범위 자체는 확정)와 운영 시작 검사 목록.
- ADR 0016: 거래 응답에 종목 이름 추가, 동시 로그인 제한 값, 화면 열기 합치기의 해석.

## 이후 마일스톤

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| M5 Admin | IMPLEMENTED_MOCK | 위 M5 표 | 어드민 TEST 2장 | – |
| M6 P0 인수 | IMPLEMENTED_MOCK | 위 M6 표 | 전체(57, 59, 60 포함) | 출시 게이트 미승인 |
| M7 실제 시세·종목·환율(국내) | IMPLEMENTED | `integrations/marketdata/ls/*`, `integrations/secret/SecretReference.java`, `WorkerConfiguration.java`, ADR 0017 | `LsSecMarketDataAdapterTest`(가짜 서버), `LsSecLiveContractTest`(실제 서버, 2026-12-28) | 유로 환율 없음. GATE-02·05 전에는 내부용 |
| M7 나스닥 | IMPLEMENTED | 〃 (`LS_SEC_OVERSEAS_ENABLED`) | 〃 | 기본으로 켬(jay 2026-12-28) |
| M7 뉴욕·아멕스 (ADR 0040) | IMPLEMENTED | 〃, `LsSecAccountReader`, `AccountImportService` | `LsSecMarketDataAdapterTest`, `LsSecAccountReaderTest`, `AccountImportIT`, `LsSecLiveContractTest`(실제 키) | 두 거래소를 `XNYS` 하나로 묶음. 주식·ETF 구분 없음(모두 STOCK). 잔고 응답의 외화시장코드 값(81·82)은 실제 계좌로 확인하지 못함 |
| M7 제공자 전환(모의 가격 내리기) | IMPLEMENTED | `ProviderActivation.java`, `JdbcMarketDataStore.activateProvider` | `ProviderActivationIT` | – |
| M7 한도·부분 실패 처리 | IMPLEMENTED | `LsSecClient.java`, `PriceFetcher.java` | `LsSecMarketDataAdapterTest`, `PriceFetcherRetryTest` | 실제 한도 초과 응답은 미확인 |
| M7 휴장 처리 | IN_PROGRESS | `AssetValuation.fxFreshness`, `pastFxRateDate`, ADR 0017-3·4 | `AssetValuationTest`, `MarketDataAcceptanceIT`, `MarketBar.test.tsx` | 실제 휴장일 응답은 아직 못 봤다(확인한 날이 거래일) |
| M7 백업 복구 검증 | IN_PROGRESS | `scripts/dev/backup/verify-restore.sh` | 데모 데이터로 통과 | 운영 크기·S3 본문·RPO/RTO(GATE-10) |
| M7 관리자 MFA | IMPLEMENTED | `AdminMfaService.java`, `admin/security/AdminMfa*.java`, `AdminMfaController.java`, V0079·V0080, ADR 0018 | `AdminMfaIT`, `TotpTest`, `AesGcmMfaSecretCipherTest`, `QrCodeTest` | 운영 키를 둘 비밀 저장소 결정(GATE-09) |
| M7 계좌 불러오기(LS증권) | IN_PROGRESS | `application/accountimport/*`, `LsSecAccountReader.java`, `core/api/accountimport/*`, `frontend/.../AccountImport.tsx`, ADR 0020 | `LsSecAccountReaderTest`(가짜 서버), `AccountImportIT`, `AccountImport.test.tsx`, `account-import.spec.ts` | 실제 계좌로는 아직 불러오지 않았다. localhost 전용(GATE-13) 꺼진 환경에서는 버튼을 그리지 않는다(`GET /me`의 `accountImportEnabled`, `AccountImport.tsx`, `AccountImport.test.tsx`) |
| M7 마이너스 현금 거부 | IMPLEMENTED | `LedgerService.java`, `LedgerMath.java`, `TransactionForm.tsx`, ADR 0021 | `LedgerRulesIT`(AT-85), `TransactionForm.test.tsx` | – |
| M7 거래 입력 현재가 | IMPLEMENTED | `MarketDataRequestService.java`, `MarketDataController.java`, `TransactionForm.tsx`, ADR 0021 | `MarketDataAcceptanceIT`(AT-86), `TransactionForm.test.tsx` | – |
| M7 일부 배정(여러 포트폴리오에 나누기) | IMPLEMENTED | `AllocationShares.java`, `PortfolioService.java`, `LedgerService.java`, V0081, `AllocationsPage.tsx`, `AllocationReductions.tsx`, ADR 0022 | `PortfolioAcceptanceIT`(AT-87·88), `TransactionForm.test.tsx`, `partial-allocation.spec.ts` | 거래 정정·삭제에서는 배정을 고를 수 없고, 배정을 먼저 줄여야 한다 |
| M7 포트폴리오에서 종목 추가·매수·입금 기록 (PF-11) | IMPLEMENTED | `AllocationShares.addPurchase`, `LedgerService.record`, `AddInstrument.tsx`, `ShortageDialog.tsx`, ADR 0023·0026 | `PortfolioAcceptanceIT`(AT-89~91·95), `ShortageDialog.test.tsx`, `add-to-portfolio.spec.ts` | – |
| M7 포트폴리오·종목별 수익률 (PF-12) | IMPLEMENTED | `PortfolioReturns`, `AllocationShares`, V0082, `PortfolioDetailPage.tsx`, ADR 0024 | `PortfolioReturnsTest`, `PortfolioAcceptanceIT`(AT-92), `PortfolioScreens.test.tsx`, `add-to-portfolio.spec.ts` | – |
| M7 이동평균 단가, 목록 수익률 (PF-12) | IMPLEMENTED | `LedgerMath.foldSecurity`, V0083, `PortfoliosPage.tsx`, ADR 0025 | `LedgerMathTest`, `LedgerRulesIT`(AT-93), `PortfolioScreens.test.tsx` | – |
| M7 자산·계좌 화면의 평단가와 수익률 (PF-12) | IMPLEMENTED | `AssetQueryService.returnOf`, `AssetTable.tsx` | `PortfolioAcceptanceIT`(AT-94), `AssetTable.test.tsx`, `add-to-portfolio.spec.ts` | – |
| M7 실물·가상 구분과 섞기 금지 (PF-13, INV-22) | IMPLEMENTED | `AccountKinds`, `AssetAccountKind`, V0084, `shared/AccountKind.tsx`, ADR 0027 | `AccountImportIT`(AT-96), `ShortageDialog.test.tsx`, `TransactionForm.test.tsx`, `AssetTable.test.tsx`, `account-import.spec.ts` | 손으로 적은 계좌는 가상 |
| M7 배정 화면의 계좌별 수량, 수량 변경과 매도 (PF-02·03·11) | IMPLEMENTED | `PortfolioService.previewShare`, `ShareDialogs.tsx`, `AllocationsPage.tsx`, ADR 0028 | `PortfolioAcceptanceIT`(AT-97), `ShareDialogs.test.tsx`, `partial-allocation.spec.ts`, `add-to-portfolio.spec.ts` | – |
| M7 리포트 공개, 내 리포트, 프로필 메뉴 (CORE 8장) | IMPLEMENTED | `ReportService.shared`, `ReportController`(`/shared-reports`), V0085, `SharedReportsPages.tsx`, `ShareReport.tsx`, `ProfileMenu.tsx`, ADR 0029 | `ReportAcceptanceIT`(AT-98·99), `SharedReports.test.tsx`, `App.test.tsx`, `portfolio.spec.ts`, `auth.spec.ts` | 공개 리포트 신고는 없다. 공개 출시 전에 정한다 |
| M7 커뮤니티 게시판을 태그로, 태그 검색 자동 완성(커뮤니티·공개 리포트) (SPEC 8·10장, S11·S12·S19) | IMPLEMENTED | V0087, `CommunityRules.tags`, `/post-tags`, `/shared-report-tags`, `shared/TagSearch.tsx`, ADR 0030 | `CommunityAcceptanceIT`(AT-101), `ReportAcceptanceIT`(AT-99), `UpgradeFromPreviousSchemaIT`, `CommunityScreens.test.tsx`, `SharedReports.test.tsx`, `community.spec.ts` | 글이 많을 때 태그 검색 속도는 재지 않음 |
| M7 운영자의 공개 리포트 숨김·복구 (ADMIN A5) | IMPLEMENTED | `CommunityModerationService.hideSharedReport`, `/admin/shared-reports`, V0086, ADR 0029 | `AdminOperationsIT`·`ReportAcceptanceIT`(AT-100), `AdminAcceptanceIT`, `SharedReports.test.tsx`, `portfolio.spec.ts` | 어드민에는 본문이 없고 회원 화면에서 읽는다 |
| 신용·미수 거래 | DEFERRED | – | – | jay 2026-12-28, 나중에. 규칙부터 정해야 한다 |
| M8 AI 연결: 키, `mcp` 모듈, 설정 화면, 초안 표시 (CORE 11.1, INV-23, S24) | IMPLEMENTED | `AiAccessKeyService`, `AiAccessKeyController`, V0088, `backend/mcp/*`, `WeightedPurchase`, `AiSettingsPage.tsx`, `PlanEditorPage.tsx`, ADR 0031 | `AiAccessKeyIT`(AT-102·103), `McpServerIT`(AT-104~109), `WeightedPurchaseTest`, `AiSettingsPage.test.tsx`, `ai-connection.spec.ts`(AT-110) | localhost 전용. 키를 직접 넣을 수 없는 AI 앱(OAuth만 되는 앱)은 연결할 수 없다 |
| M8 AI가 가상 자산만 조회·생성·수정·삭제, 실물 차단 (CORE 11.1, INV-23) | IMPLEMENTED | `VirtualScope`, `AccountTools`, `PortfolioTools`, `ReportTools`, V0089(`portfolio.held_real_assets`, `portfolio_report_draft.ai_written`), `ReportEditorPage.tsx`, ADR 0032 | `McpManagementIT`(AT-111~116), `McpServerIT`(AT-106), `UpgradeFromPreviousSchemaIT`(AT-113), `ai-connection.spec.ts`(AT-110) | V0089 전에 실물 계좌를 이미 지운 포트폴리오는 실물이었는지 알 수 없어 막지 못한다. |
| 포트폴리오 삭제: 이름 재입력 확인 (PF-01, CORE 7·11.1, ADR 0033) | IMPLEMENTED | `PortfolioDeletionService`, `DELETE /portfolios/{id}`, `PortfolioDetailPage.tsx`, `PortfolioTools`(`delete_portfolio`) | `PortfolioAcceptanceIT`(AT-117), `McpManagementIT`(AT-112·118), `PortfolioScreens.test.tsx`, `portfolio-delete.spec.ts` | 되돌릴 수 없다. 스키마 변경 없음 |
| 배포 파이프라인: 검증 → 이미지 → 배포, 스테이징(http)·TLS·MySQL·S3 자격 증명·최초 관리자 명령 (ARCH 3·5.1·6장, ADR 0034·0035·0037) | IN_PROGRESS | `docker/compose/*.yaml`, `scripts/ops/deploy.sh`·`deploy.bat`, `frontend/nginx.conf`(`TRUSTED_PROXY`), `FirstOperatorConfiguration`, `ProductionReadinessGuard`(`APP_ENV=stage`) | `ProductionReadinessGuardTest`(AT-57·122). 배포 흐름은 로컬 연습 스택에서 수동 확인(README 7장) | 미실행: 실제 서버 배포, `APP_ENV=prod` 기동, 실제 인증서 발급, 실제 S3, 실제 시세 키·실제 S3로 스테이징 기동, `--context` 원격 배포. 다음: 운영 DB 백업 스크립트, 출시 게이트 |
| 계정은 관리자가 만들고 메일은 보내지 않는다: 가입·이메일 확인·재설정 메일 제거, 일회용 비밀번호 설정 링크 (AUTH-01·02·04, admin SPEC A3·A9, ADR 0036) | IMPLEMENTED | `AccountProvisioningService`, `PasswordResetService`, `IamAdminService`(`createUser`·`issuePasswordLink`), `UserAdminController`, `user-new.html`·`password-link.html`, `AdminForms.submitShowingOnce`, V0090, `PasswordResetPage.tsx`, `LoginPage.tsx` | `AuthAcceptanceIT`(AT-01·02·09), `AuthRulesIT`, `AdminAccountCreationIT`(AT-119~121), `App.test.tsx`, `e2e/auth.spec.ts` | 스스로 가입·비밀번호 되찾기 불가(관리자 필요). 이메일은 확인하지 않는다. 약관 동의 받을 자리가 없어졌다(공개 서비스 전에 정할 것) |
| 운영자 계정 분리: 운영자 계정·그룹 소속·비밀번호 토큰·세션·2단계 인증을 회원 계정과 따로 둠, 관리자 페이지 전용 로그인·쿠키, 운영자 관리 화면, 작업자 기록의 운영자 열 (admin SPEC A1·A2·A9, ADR 0039) | IMPLEMENTED | Flyway V0091~V0097, `common/.../domain/identity/OperatorAccount.java`, `application/operator/{OperatorAccountStore,OperatorSessionStore,OperatorService,OperatorAuthenticationService,OperatorProvisioningService}`, `persistence/operator/Jdbc{OperatorAccount,OperatorSession}Store`, `security/{AuthenticatedOperator,OperatorSessionLogin,OperatorStateFilter}`, `application/iam/{IamAdminService,IamManagementService,AuditLog}`, `application/admin/OperatorGuard`, `admin/.../web/{OperatorAdminController,AdminPasswordController,AdminAuthController}`, `admin/.../security/AdminSecurityConfiguration`, `templates/admin/{operators,operator,operator-new,operator-password-link,password}.html`, `admin/.../application.yml`(쿠키 `KHARMINE_ADMIN_SESSION`), `core/.../ops/FirstOperatorConfiguration`, `core/.../seed/{LocalAdminSeeder,BootstrapAdminConfiguration}` | `AdminOperatorAccountIT`(AT-123~125), `UpgradeFromPreviousSchemaIT`(AT-126) | 2026-12-30 모듈 테스트 통과(common 182, admin 44, core 163, worker 23, mcp 23). 로컬 스택에서 쿠키 분리와 교차 로그인 거부를 브라우저로 수동 확인. 세션 쿠키 이름·경로는 `kharmine.session.cookie-name`·`cookie-path`로 앱마다 정한다. `SPRING_SESSION` 테이블은 두 앱이 같이 쓴다(쿠키·주체 종류로 분리). 운영자 세션 목록 화면은 없다. 운영자 비밀번호 설정 화면은 스크립트가 필요하다 |
| M9 수익률 그래프: 일별 시가·고가·저가·종가 저장·동기화(08:00·16:10), 앞 날 보유분 기준 일별·주별·월별 수익률, 종합·국장·미장 선택(종합은 전날까지), 값 선택: 수익률(매입가 기준)·수익금(평가 손익 + 확정 손익, 종합·국장 원화·미장 달러)·기준가(가격 흐름, 캔들형), 개요의 총 확정 손익과 항목별 현재가, 커서를 따라다니는 값 메모(스크롤 없음), 매매·입출금 메모, 거래내역 날짜 링크 (CORE 9·14장, ARCH 8.1·11·12.1, ADR 0041) | IMPLEMENTED | `V0098`·`V0099`, `MarketDataAdapter.getDailyCloses`(MOCK·LS `t8410`·`g3204`), `MarketClose`, `DailyCloseSynchronizer`, `dailyCloseSyncJob`, `ReturnSeries`(기준가), `OwnedSeries`(매입가 기준), `PortfolioReturnsService`, `GET /portfolios/{id}/returns`, `ReturnsChart.tsx`, `TransactionsPage.tsx` | AT-127 `ReturnSeriesTest`, AT-128 `MarketCloseTest`·`WorkerAcceptanceIT`, AT-129~132·134~136 `PortfolioReturnsIT`, AT-134 `ReturnSeriesTest`, AT-136 `OwnedSeriesTest`, AT-135 `MarketCloseTest`, AT-133 `ReturnsChart.test.tsx`·`TransactionsPage.test.tsx`, `LsSecMarketDataAdapterTest`, `LsSecLiveContractTest`(실제 키) | 현금·환율 변동·당일 매매 차익 제외. 캔들의 고저는 종목별 고저의 합(실제 장중 고저 아님). 일부만 담은 자산의 확정 손익은 담은 비율로 나눔. 확정 손익에 수수료·세금 없음. 액면분할일은 수량을 고쳐 적기 전까지 튐. 환율 없는 통화의 API 수준 테스트는 없음(단위 테스트만). E2E 없음. MCP 도구 없음 |
