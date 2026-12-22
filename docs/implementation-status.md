# 구현 진행표

상태: `NOT_STARTED`, `IN_PROGRESS`, `IMPLEMENTED_MOCK`, `IMPLEMENTED`, `BLOCKED_EXTERNAL`, `DEFERRED`.
TODO 메서드·무조건 성공 API·가짜 CRUD·화면만 있는 기능은 `IMPLEMENTED`가 아니다. 실행 결과는 [`test-results.md`](test-results.md).

최종 갱신: 2026-12-22 (M2 구현. 필수 AT 중 AT-40은 M3로 넘김, 브랜치 `m2-ledger-market`)

## M0 저장소

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| M0-01 저장소 구조: backend 모듈 4개, 의존 방향 `core\|admin\|worker → common` | IMPLEMENTED | `backend/settings.gradle.kts`, `backend/build.gradle.kts`(`verifyModuleDependencies`) | `./gradlew check`에 포함 | – |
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
| M0-13 Compose(mysql, migrate, api, admin, worker, web, mailpit, objectstore), 포트 localhost 바인딩, DB 계정 분리 | IMPLEMENTED | `compose.yaml`, `backend/Dockerfile`, `frontend/Dockerfile`, `frontend/nginx.conf`, `docker/mysql/init/` | `./scripts/verify.sh --compose`(9개 항목), 런타임 계정 DDL 거부 수동 확인 | mailpit·objectstore는 떠 있기만 하고 아직 쓰는 코드가 없다(M1 메일, M3 리포트) |
| M0-14 스크립트 | IMPLEMENTED | `scripts/dev-init.sh`, `verify.sh`, `reset-dev-data.sh`, `bootstrap-dev-user.sh` | dev-init 2회 실행(두 번째는 .env 유지) 수동 확인, verify 전체 실행 | `bootstrap-dev-user.sh`는 M1에서 구현(대화형 부분은 `미실행`). `reset-dev-data.sh`는 실행해 보지 않았다(`미실행`: 데이터 삭제 스크립트) |
| M0-15 시세 어댑터 인터페이스(ARCH 11장) | IN_PROGRESS | `common/.../domain/marketdata/*` | 없음(인터페이스·값 타입만) | 구현 없음. `MockMarketDataAdapter`는 M2 |
| M0-16 로컬 S3 호환 서버 선정 | IMPLEMENTED | `compose.yaml`(objectstore), ADR 0002 | curl SigV4 수동 확인(조건부 쓰기 412, 체크섬 400, 버전 관리) | AWS SDK for Java로는 `미실행`(M3) |
| 리포트 본문용 실제 S3 버킷(dev, DB 6.1) | IN_PROGRESS | `scripts/aws/create-report-bucket.sh` → `kharmine-reports-dev-167684846858`(ap-northeast-2) | 2026-12-22 AWS CLI 수동 확인: 버전 관리 Enabled, 퍼블릭 차단 4개 true, 조건부 쓰기 재PUT `PreconditionFailed`, http 403, 익명 403 | 암호화는 SSE-S3(최소 기준). SSE-KMS 키, api·worker용 IAM 역할(ARCH 5.1 권한 최소화)은 아직 없음. 루트 자격 증명으로 만들었음. 앱 코드는 M3 |
| 로컬 데모 데이터 자동 적재(seed) | IN_PROGRESS | `backend/core/.../seed/*`, `application-seed.yml`, `compose.yaml`(seed 서비스: migrate → seed → api·admin·worker), `scripts/verify.sh` | `SeedRunnerTest`(9), `SeedProfileIT`(2), `NoSeedOutsideProfileIT`(1), Compose seed 종료 코드 0, `APP_ENV=prod`로 실행 시 종료 코드 1 수동 확인 | M1에서 데모 사용자 A·B 추가. 계좌·거래·종목(M2), 포트폴리오·목표(M3)는 해당 마일스톤에서 `DevSeeder`로 추가 |
| M0-17 문서: ADR, 진행표, 의존성 근거, README | IMPLEMENTED | `docs/**`, `README.md` | – | `docs/openapi.yaml`, `query-plans.md`, `threat-model.md`, `operations-runbook.md`는 해당 마일스톤에서 작성 |
| CI(호스팅) | DEFERRED | – | – | CI 플랫폼 미정. `scripts/verify.sh`가 단일 진입점(ADR 0006) |

## M1 인증·소유권 (+어드민 IAM)

필수 AT: 코어 01~05, 09 / 어드민 06~08, 10, 52~53. 실행 결과는 [`test-results.md`](test-results.md).

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| AUTH-01 가입(이메일·비밀번호·닉네임) | IMPLEMENTED | `common/.../application/identity/RegistrationService.java`, `domain/identity/*`, `core/.../api/auth/RegistrationController.java`, Flyway V0005~V0007 | AT-01, `AuthRulesIT`(중복 이메일·닉네임·입력 검증), `IdentityRulesTest` | 이미 가입된 이메일의 응답 방식은 ADR 0007(확인 필요). 약관 동의는 스펙에 없어 넣지 않음 |
| AUTH-02 이메일 확인(24시간, 일회용, 해시 저장) | IMPLEMENTED | `RegistrationService`, `integrations/mail/SmtpAccountMailer.java` | AT-01, AT-02, `AuthRulesIT`(만료·재발송·해시 저장), Playwright | 로컬은 Mailpit. 운영 SMTP 설정·발신 주소는 미정 |
| AUTH-03 서버 세션 로그인·로그아웃, 세션 회전, CSRF | IMPLEMENTED | `AuthenticationService`, `common/.../security/SessionLogin.java`, `core/.../api/auth/SessionController.java`, `CsrfController.java`, `core/.../security/SecurityConfiguration.java` | AT-02, AT-03, AT-04, `AuthRulesIT`(요청 제한·절대 만료) | 요청 제한은 프로세스 메모리(ARCH D-01). 재시작하면 초기화된다 |
| AUTH-04 비밀번호 재설정(30분, 일회용, 전 세션 폐기) | IMPLEMENTED | `PasswordResetService`, `PasswordController.java` | AT-09(재사용·만료), Playwright | – |
| AUTH-05 본인 세션 조회·개별 종료·다른 세션 전체 종료 | IMPLEMENTED | `SessionService`, `persistence/identity/JdbcSessionStore.java`, `MeController.java`, Flyway V0008 | AT-05, `AuthRulesIT`(세션 목록·종료) | 끊긴 `user_session_activity` 정리는 HOUSEKEEPING(M2) |
| AUTH-06 정지 계정은 다음 요청부터 거부(매 요청 상태 확인) | IMPLEMENTED | `common/.../security/AccountStateFilter.java`, `AccountService.currentAccount` | AT-10(api·admin), `AuthRulesIT`(세션이 살아 있어도 거부) | "새 배치·결과 발행 차단" 부분은 배치가 생기는 M2 |
| AUTH-07 탈퇴 요청 | NOT_STARTED | – | – | `POST /me/withdrawal-requests`는 작업 큐(`job_request`, M2)와 라벨(M4)이 필요. AT-60은 M6 |
| 비밀번호 Argon2id(64 MiB·반복 3·병렬 1), 변경 | IMPLEMENTED | `integrations/crypto/Argon2PasswordHasher.java`, `AccountService.changePassword` | `AuthRulesIT`(해시 형식·변경) | – |
| 본인 프로필 `GET/PATCH /me`(If-Match, ETag) | IMPLEMENTED | `MeController.java`, `persistence/identity/JpaUserAccountStore.java` | AT-01, `AuthRulesIT`(428·412·200) | 응답의 "라벨 설정"은 M4 |
| 재인증 `POST /reauthentications`(5분) | IN_PROGRESS | `SessionController.java`, `common/.../security/Reauthentication.java`, admin `/admin/reauthenticate` | `AuthRulesIT`, `AdminAcceptanceIT`(returnTo 검증) | 재인증을 요구하는 동작(계좌 삭제·탈퇴·IAM 폼)이 아직 없어 "없으면 403" 경로는 미검증 |
| 소유권 공통 정책(타인 자원 404) | IN_PROGRESS | `SessionService.terminateOwn` | AT-05(세션) | M1의 소유 자원은 세션뿐. 금융 자원의 소유자 조건 쿼리·복합 FK는 M2 |
| 권한 모델(그룹→역할→권한), 기본 역할·그룹 | IMPLEMENTED | Flyway V0009~V0018, `persistence/iam/JdbcIamStore.java`, `domain/iam/Permissions.java` | AT-06(부분), `UpgradeFromPreviousSchemaIT`(기본 데이터 수) | 그룹·역할 편집 화면과 유스케이스는 M5 |
| 그룹 멤버 추가·제거, 정지·해제, 세션 종료(운영자) | IMPLEMENTED | `common/.../application/iam/IamAdminService.java` | AT-07, AT-53, `IamAcceptanceIT` | Admin 화면(폼)은 M5. 지금은 유스케이스와 테스트만 있다 |
| INV-18 마지막 IAM 관리자 보호 | IMPLEMENTED | `IamAdminService`(`iam_guard` 행 잠금), Flyway V0015 | AT-08(동시 제거 5회 반복, 제거·정지). 잠금을 빼면 테스트가 실패함을 확인 | – |
| 감사 로그(추가만) | IMPLEMENTED | `application/iam/AuditLog.java`, `persistence/iam/JdbcAuditLogStore.java`, `persistence/RuntimeGrantsCallback.java`, Flyway V0016 | `RuntimeGrantsIT`(런타임 계정 UPDATE·DELETE 거부), `IamAcceptanceIT`(내용·비밀값 없음) | 조회 화면은 M5. `trace_id`는 아직 채우지 않는다 |
| Admin 로그인·로그아웃·재인증, 화면별 권한 규칙 | IMPLEMENTED | `backend/admin/**` | AT-52, AT-07, AT-10, `AdminAcceptanceIT`(10) | 운영 화면(M5)이 없어 권한이 있으면 404, 없으면 403. 일회용 제출 토큰·version 숨김 필드는 폼이 생기는 M5 |
| AT-06 ADMIN의 타인 금융 API 거부 | IMPLEMENTED | 권한 레지스트리, 소유자 조건 쿼리(`JdbcLedgerStore`) | `IamAcceptanceIT`, `LedgerAcceptanceIT`(관리자가 남의 계좌·거래 요청 → 404) | – |
| 최초 관리자(로컬) | IMPLEMENTED | `core/.../seed/BootstrapAdminConfiguration.java`, `scripts/bootstrap-dev-user.sh`, `core/.../seed/LocalAdminSeeder.java`(`.env`의 `BOOTSTRAP_ADMIN_*`, ADR 0009) | `SeedProfileIT`(`.env` 값으로 생성·기존 비밀번호 유지·일부만 설정 시 실패·짧은 비밀번호 거부), Compose에서 수동 확인(생성 종료 코드 0, `APP_ENV=prod` 종료 코드 1, 출력에 이메일·비밀번호 없음) | 스크립트의 대화형 입력 부분은 `미실행`(터미널 필요). 운영의 최초 관리자 절차는 Runbook(M5) |
| 로컬 데모 사용자 A·B | IMPLEMENTED | `core/.../seed/DemoUsersSeeder.java`, `compose.yaml`(seed) | `SeedProfileIT`(2회 실행해도 2명, 기본 비밀번호 없음), Compose 로그인 확인 | 계좌·거래(M2), 포트폴리오(M3) 데이터는 해당 마일스톤 |
| 프런트 S01 인증 4종, 로그인 후 틀, S13 보안 | IMPLEMENTED | `frontend/src/features/auth/**`, `features/settings/SecuritySettingsPage.tsx`, `app/AppLayout.tsx` | Vitest 18건, Playwright 2건 | S13의 프로필(닉네임)·계정(차단·탈퇴) 탭은 미구현. "데모 시세" 배너는 서버가 시세 모드를 알려 주는 M2에 추가 |
| Playwright E2E | IN_PROGRESS | `frontend/e2e/auth.spec.ts`, `playwright.config.ts` | 가입→확인→로그인→세션→로그아웃, 재설정 | Admin 주요 흐름 E2E는 화면이 생기는 M5 |
| OpenAPI | NOT_STARTED | – | – | `docs/openapi.yaml`과 계약 테스트는 아직 없다(M6 산출물, 엔드포인트가 늘어난 뒤 작성) |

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
| AT-40 이전 평가가 포인터를 후퇴시키지 못함 | DEFERRED | – | – | 평가 스냅샷·포인터가 M3에 생긴다 |
| 프런트 S02 대시보드(자산 요약), S03 계좌, S14 계좌 상세·거래 입력, S04 자산, S05 거래내역, 시세 바·데모 배너 | IN_PROGRESS | `frontend/src/features/{accounts,assets,transactions}/**`, `shared/MarketBar.tsx`, `shared/format.ts` | Vitest 20건, Playwright `ledger.spec.ts` | 거래 정정 화면·계좌 삭제 화면·자산의 기관명·시장·통화 필터는 없다(API는 있음). 대시보드의 포트폴리오 카드·이탈 요약은 M3 |
| 로컬 데모 원장(사용자 A fixture) | IMPLEMENTED | `core/.../seed/DemoLedgerSeeder.java` | `SeedProfileIT`, Compose에서 데모 A 합계 10,000,000 확인 | 사용자 B의 데이터는 없다 |

## 확인이 필요한 결정

- ADR 0004: 프레임워크 공식 스키마를 한 파일에 그대로 둔 것("DDL 하나씩" 규칙의 예외).
- ADR 0005: 잠정 오류 코드 `INVALID_REQUEST`, `INTERNAL_ERROR`. 확정되면 REST_API 3장 표에 추가.
- ADR 0006: M0 범위(admin 골격 포함, 마이그레이션 범위, CI, Playwright, 브랜치).
- ADR 0007: 인증 동작의 빈칸(이미 가입된 이메일 응답, 상태 안내 코드, 토큰 위치, 비밀번호 변경 시 세션 등)과 잠정 오류 코드 4개.
- ADR 0008: PK를 UUIDv7 + BINARY(16) 표준 순서로 저장(문서의 `UUID_TO_BIN(uuid, 1)` 표기와 다름).
- ADR 0010: M2 결정 중 잠정 코드 `ACCOUNT_ARCHIVED`, ADJUSTMENT의 의미(차이 기록), 음수가 되는 정정·삭제 거부.

## 이후 마일스톤

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| M3 포트폴리오 | NOT_STARTED | – | AT-15~29, 45, 58, 68~80 + 속성 테스트 | – |
| M4 커뮤니티 | NOT_STARTED | – | AT-25, 46~51 | – |
| M5 Admin | NOT_STARTED | – | 어드민 TEST 2장 | – |
| M6 P0 인수 | NOT_STARTED | – | 전체(57, 59, 60 포함) | – |
| M7 P1 실제 시세 | NOT_STARTED | – | 계약 테스트 | 운영자 키·약관 확인 필요(GATE-02·05) |
