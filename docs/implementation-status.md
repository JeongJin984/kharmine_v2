# 구현 진행표

상태: `NOT_STARTED`, `IN_PROGRESS`, `IMPLEMENTED_MOCK`, `IMPLEMENTED`, `BLOCKED_EXTERNAL`, `DEFERRED`.
TODO 메서드·무조건 성공 API·가짜 CRUD·화면만 있는 기능은 `IMPLEMENTED`가 아니다. 실행 결과는 [`test-results.md`](test-results.md).

최종 갱신: 2026-12-22 (M0 완료, 브랜치 `m0-repository`)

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
| M0-14 스크립트 | IN_PROGRESS | `scripts/dev-init.sh`, `verify.sh`, `reset-dev-data.sh`, `bootstrap-dev-user.sh` | dev-init 2회 실행(두 번째는 .env 유지) 수동 확인, verify 전체 실행 | `bootstrap-dev-user.sh`는 실패만 한다(사용자 테이블이 생기는 M1에서 구현). `reset-dev-data.sh`는 실행해 보지 않았다(`미실행`: 데이터 삭제 스크립트) |
| M0-15 시세 어댑터 인터페이스(ARCH 11장) | IN_PROGRESS | `common/.../domain/marketdata/*` | 없음(인터페이스·값 타입만) | 구현 없음. `MockMarketDataAdapter`는 M2 |
| M0-16 로컬 S3 호환 서버 선정 | IMPLEMENTED | `compose.yaml`(objectstore), ADR 0002 | curl SigV4 수동 확인(조건부 쓰기 412, 체크섬 400, 버전 관리) | AWS SDK for Java로는 `미실행`(M3) |
| 리포트 본문용 실제 S3 버킷(dev, DB 6.1) | IN_PROGRESS | `scripts/aws/create-report-bucket.sh` → `kharmine-reports-dev-167684846858`(ap-northeast-2) | 2026-12-22 AWS CLI 수동 확인: 버전 관리 Enabled, 퍼블릭 차단 4개 true, 조건부 쓰기 재PUT `PreconditionFailed`, http 403, 익명 403 | 암호화는 SSE-S3(최소 기준). SSE-KMS 키, api·worker용 IAM 역할(ARCH 5.1 권한 최소화)은 아직 없음. 루트 자격 증명으로 만들었음. 앱 코드는 M3 |
| 로컬 데모 데이터 자동 적재(seed) | IN_PROGRESS | `backend/core/.../seed/*`, `application-seed.yml`, `compose.yaml`(seed 서비스: migrate → seed → api·admin·worker), `scripts/verify.sh` | `SeedRunnerTest`(9), `SeedProfileIT`(2), `NoSeedOutsideProfileIT`(1), Compose seed 종료 코드 0, `APP_ENV=prod`로 실행 시 종료 코드 1 수동 확인 | **넣는 데이터가 아직 없다**(업무 테이블이 없음). 틀만 있다. M1부터 `DevSeeder`를 추가: 사용자 A·B(M1), TEST 3장 계좌·거래·종목 X/Y/Z(M2), 포트폴리오·목표(M3). 데모 사용자 비밀번호를 어떻게 줄지 미정(커밋된 기본 비밀번호 금지) |
| M0-17 문서: ADR, 진행표, 의존성 근거, README | IMPLEMENTED | `docs/**`, `README.md` | – | `docs/openapi.yaml`, `query-plans.md`, `threat-model.md`, `operations-runbook.md`는 해당 마일스톤에서 작성 |
| CI(호스팅) | DEFERRED | – | – | CI 플랫폼 미정. `scripts/verify.sh`가 단일 진입점(ADR 0006) |

## 확인이 필요한 결정

- ADR 0004: 프레임워크 공식 스키마를 한 파일에 그대로 둔 것("DDL 하나씩" 규칙의 예외).
- ADR 0005: 잠정 오류 코드 `INVALID_REQUEST`, `INTERNAL_ERROR`. 확정되면 REST_API 3장 표에 추가.
- ADR 0006: M0 범위(admin 골격 포함, 마이그레이션 범위, CI, Playwright, 브랜치).

## 이후 마일스톤

| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |
|---|---|---|---|---|
| M1 인증·소유권(+어드민 IAM) | NOT_STARTED | – | AT-01~05, 09 / 어드민 AT-06~08, 10, 52~53 | – |
| M2 원장·시세 | NOT_STARTED | – | AT-11~14, 30~43, 54~56, 63~67 | – |
| M3 포트폴리오 | NOT_STARTED | – | AT-15~29, 45, 58, 68~80 + 속성 테스트 | – |
| M4 커뮤니티 | NOT_STARTED | – | AT-25, 46~51 | – |
| M5 Admin | NOT_STARTED | – | 어드민 TEST 2장 | – |
| M6 P0 인수 | NOT_STARTED | – | 전체(57, 59, 60 포함) | – |
| M7 P1 실제 시세 | NOT_STARTED | – | 계약 테스트 | 운영자 키·약관 확인 필요(GATE-02·05) |
