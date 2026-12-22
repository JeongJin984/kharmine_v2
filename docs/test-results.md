# 테스트 실행 결과

## 2026-12-22 M0

환경: Windows 11, Docker 29.7.2, 호스트 JDK 26.0.2(Gradle 실행) + 툴체인 JDK 21(컴파일·테스트), Node 24.20.0.

### 실행한 명령

```bash
./scripts/dev-init.sh
docker compose --profile dev up --build -d --wait
./scripts/verify.sh --compose      # 종료 코드 0
```

`verify.sh`가 실행한 것: `npm ci`, `npm run typecheck`, `./gradlew check`, `npm test`, `npm run build`, `./gradlew assemble`, `npm audit --audit-level=high`, Compose 서비스 확인.

### 통과

| 대상 | 테스트 | 건수 |
|---|---|---:|
| common 단위 | `DecimalPolicyTest` | 5 |
| common 구조 | `ArchitectureTest` (ArchUnit) | 6 |
| common 통합(MySQL 9.7.4) | `EmptyDatabaseMigrationIT` | 1 |
| core 통합(MySQL 9.7.4) | `ApiBoundaryIT` | 5 |
| core 통합(MySQL 9.7.4) | `MigrateProfileIT` | 1 |
| admin 통합(MySQL 9.7.4) | `AdminBoundaryIT` | 3 |
| worker 통합(MySQL 9.7.4) | `BatchJdbcJobRepositoryIT` | 1 |
| frontend | `client.test.ts`, `App.test.tsx` | 6 |

백엔드 22건, 프런트 6건. 실패·건너뜀 0. `npm audit`: 취약점 0.

Compose 확인(9개 모두 ok): web 200, api health 200, web 경유 `/api/v1/me` 401(JSON 봉투), admin health 200, web 경유 `/admin` 401, mailpit 200, objectstore 익명 403, worker running, migrate 종료 코드 0.

수동 확인: 런타임 DB 계정 권한은 `SELECT, INSERT, UPDATE, DELETE`뿐이고 `CREATE TABLE`은 거부됨. `flyway_schema_history`에 0001~0004 성공. CSRF 토큰 없는 POST는 403 `CSRF_INVALID`. SeaweedFS 4.59 조건부 쓰기·체크섬·버전 관리(ADR 0002).

### 실패

없음. 진행 중 한 번 실패했다가 고친 것: Compose `migrate`가 웹 없는 모드에서 `HttpSecurity` 빈이 없어 시작 실패 → 보안 설정을 서블릿 웹 조건부로 바꾸고 `MigrateProfileIT`를 추가.

### 미실행

| 항목 | 이유 |
|---|---|
| 인수 테스트 AT-xx | M0에는 필수 AT가 없다(TEST 7장) |
| Playwright E2E | 대상 화면이 없다. M1부터 |
| 직전 스키마 버전에서 업그레이드 | 이전 버전이 없다. M1부터 |
| OpenAPI 계약 테스트 | 업무 엔드포인트가 없다 |
| AWS SDK for Java로 S3 호환 서버 호출 | 리포트 저장 코드가 없다. M3 |
| `scripts/reset-dev-data.sh` | 데이터를 지우는 스크립트라 실행하지 않음(문법 검사만) |
| `scripts/dev-init.sh`의 CRLF 체크아웃 경로 | LF 파일로만 실행함 |
| 호스팅 CI | CI 플랫폼 미정 |
| 포맷·정적 검사 단계 | 도구 미정. 컴파일 경고는 `-Xlint:all -Werror`로 실패 처리 |

## 2026-12-22 M1

환경은 M0와 같다. 추가로 Playwright 1.66.1(Chromium).

### 실행한 명령

```bash
./scripts/dev-init.sh                         # 기존 .env에 새 항목 3개만 덧붙임
docker compose --profile dev down --volumes   # DB 계정 권한 방식이 바뀌어 로컬 볼륨을 새로 만듦
./scripts/run.sh up --build
./scripts/verify.sh --compose                 # 종료 코드 0
```

### 통과

| 대상 | 테스트 | 건수 |
|---|---|---:|
| common 단위 | `IdentityRulesTest`, `DecimalPolicyTest` | 30 |
| common 구조 | `ArchitectureTest` | 8 |
| common 통합(MySQL 9.7.4) | `EmptyDatabaseMigrationIT`, `UpgradeFromPreviousSchemaIT`, `RuntimeGrantsIT` | 4 |
| core 통합(실제 HTTP·세션) | `AuthAcceptanceIT`(AT-01~05, 09, 10) | 8 |
| core 통합 | `AuthRulesIT` | 13 |
| core 통합 | `IamAcceptanceIT`(AT-06 부분, 08, 53) | 6 |
| core 통합 | `ApiBoundaryIT`, `MigrateProfileIT`, `SeedProfileIT`, `NoSeedOutsideProfileIT`, `SeedRunnerTest` | 20 |
| admin 통합(실제 HTTP·세션) | `AdminAcceptanceIT`(AT-07, 10, 52) | 10 |
| worker 통합 | `BatchJdbcJobRepositoryIT` | 1 |
| frontend | `client.test.ts`, `App.test.tsx` | 18 |
| 브라우저 E2E | `e2e/auth.spec.ts` | 2 |

백엔드 100건, 프런트 18건, E2E 2건. 실패·건너뜀 0. `npm audit`: 취약점 0. Compose 확인 11개 모두 ok.

**필수 AT:** AT-01, 02, 03, 04, 05, 09(코어), AT-07, 08, 10, 52, 53(어드민) 통과. **AT-06은 부분**: 금융 API가 아직 없어 "ADMIN이 타인 금융 API 요청 → 거부"를 요청으로 검증하지 못했고, 권한 목록에 타인 금융 열람 권한이 없음만 확인했다. M2에서 마저 검증한다.

AT-08 검증 방법: 관리자 2명이 서로를 동시에 제거하는 것을 5회 반복해 매번 1명이 남는지 확인. `iam_guard` 잠금(`FOR UPDATE`)을 일부러 빼면 이 테스트가 실패하는 것도 확인했다(확인 후 원복).

Compose에서 수동 확인(프록시 `localhost:8088` 경유): 가입 201 → 확인 전 로그인 403 `EMAIL_NOT_VERIFIED` → Mailpit의 메일 링크(`/verify-email#token=…`) → 확인 201, 재사용 422 → 로그인 201 → `/me` 200 → 같은 세션 쿠키로 `/admin` 403(일반 회원) → 로그아웃 후 401. 데모 사용자 A 로그인 201. 최초 관리자 생성 후 `/admin/login` → `/admin` 200, 같은 세션으로 `/api/v1/me` 200(api·admin 세션 공유). 런타임 DB 계정으로 `audit_log` UPDATE·DELETE와 `CREATE TABLE`이 거부됨. api·web 로그에 토큰·비밀번호 없음(검색 0건).

### 실패했다가 고친 것

- `IamAcceptanceIT` 2건: 테스트 격리 문제(다른 테스트가 만든 관리자가 수에 포함, 같은 시각 기록의 정렬 가정). 테스트를 고쳤다.
- `AdminAcceptanceIT` 3건: POST가 거부될 때 403 화면이 405를 냈다(403 화면이 GET만 받음) → 고침. 템플릿 검사가 주석의 `th:utext` 글자에 걸림 → 주석 수정.
- Playwright 1건: "메일을 확인하세요" 화면이 열려 있는 탭에서 메일 링크를 열면 주소 조각만 바뀌어 아무 일도 일어나지 않았다 → 조각 변경에도 반응하도록 고침.

### 미실행

| 항목 | 이유 |
|---|---|
| AT-06의 요청 검증 | 금융 API가 없다. M2 |
| AT-10의 "새 배치·결과 발행 차단" | 배치 작업이 없다. M2 |
| `scripts/bootstrap-dev-user.sh`의 대화형 입력 | 터미널 입력이 필요하다. 스크립트가 부르는 컨테이너 명령은 같은 환경변수로 직접 실행해 확인했다 |
| `scripts/run.bat`의 새 `.env` 항목 덧붙이기 | 구현하지 않았다. 기존 `.env`에 새 항목을 덧붙이는 것은 `dev-init.sh`만 한다 |
| Admin 화면 Playwright E2E | 운영 화면이 없다. M5 |
| OpenAPI 계약 테스트 | `docs/openapi.yaml`이 아직 없다 |
| 재인증이 없을 때의 403 `REAUTHENTICATION_REQUIRED` | 재인증을 요구하는 동작이 아직 없다 |
| 실제 SMTP 서버 발송 | 로컬 Mailpit으로만 확인 |

### 2026-12-22 추가: `.env`로 로컬 관리자 만들기 (ADR 0009)

- `./gradlew :core:test`: 50건 통과(`SeedProfileIT` 7건 포함). 다른 모듈은 다시 돌리지 않았다(변경 없음).
- Compose 수동 확인: 값이 비어 있으면 seed가 "만들지 않음"으로 끝남(종료 코드 0) / 셋 다 주면 계정 생성 후 `/admin/login` → `/admin` 200 / 이메일만 주면 seed 종료 코드 1과 안내 문구 / seed 로그에 이메일·비밀번호 없음(검색 0건).
- 값은 셸 환경변수로 주어 확인했다(Compose가 `.env`와 같은 방식으로 읽는다). 실제 `.env` 파일에 값을 적어 띄우는 것은 `미실행`(사용자 `.env`에 임의 값을 적지 않기 위해).
- 고친 것: `SeedProfileIT`가 단독 실행에서 실패하던 문제(Flyway 켜기 설정이 공용 설정에 덮여, 다른 테스트가 먼저 DB를 만들어 줄 때만 통과).

## 2026-12-22 M2

환경은 M1과 같다.

### 실행한 명령

```bash
./scripts/run.sh up --build
./scripts/verify.sh --compose      # 종료 코드 0 (마지막 실행)
cd backend && ./gradlew check      # .env를 셸에 export한 상태로도 실행해 통과 확인
```

### 통과

| 대상 | 테스트 | 건수 |
|---|---|---:|
| common 단위 | `LedgerMathTest`, `AssetValuationTest`, `IdentityRulesTest`, `DecimalPolicyTest` | 48 |
| common 구조·통합 | `ArchitectureTest`, `EmptyDatabaseMigrationIT`, `UpgradeFromPreviousSchemaIT`, `RuntimeGrantsIT` | 12 |
| core 통합(실제 HTTP) | `LedgerAcceptanceIT`(AT-12, 30~35, 54, 05·06) | 9 |
| core 통합 | `LedgerRulesIT` | 9 |
| core 통합 | `MarketDataAcceptanceIT`(AT-11, 13, 14, 37, 39, 42, 55, 56, 63~67) | 15 |
| core 통합 | 인증·IAM·seed·경계(M0·M1 것 + seed 데모 원장) | 51 |
| admin 통합 | `AdminAcceptanceIT` | 10 |
| worker 통합(Spring Batch) | `WorkerAcceptanceIT`(AT-36, 38, 41, 42, 43), `BatchJdbcJobRepositoryIT` | 10 |
| frontend | `client.test.ts`, `App.test.tsx`, `format.test.ts` | 20 |
| 브라우저 E2E | `auth.spec.ts`(2), `ledger.spec.ts`(1) | 3 |

백엔드 164건, 프런트 20건, E2E 3건. 실패·건너뜀 0. `npm audit`: 취약점 0. Compose 확인 11개 모두 ok.

**필수 AT:** 11~14, 30~39, 41~43, 54~56, 63~67 통과. **AT-40은 미실행**(평가 스냅샷·포인터가 M3에 생김). M1에서 부분이던 AT-06은 이번에 요청으로 검증했다(관리자가 남의 계좌·거래를 요청 → 404).

Compose에서 수동 확인: 기존 M1 DB 위에 마이그레이션 46개까지 올라감(빈 DB가 아닌 업그레이드). seed가 데모 A의 계좌 2개·거래 5건을 만듦. 데모 A로 로그인해 시세 갱신을 요청하면 2초 안에 DONE이 되고 전체 합계 10,000,000 KRW, `priceSource=MOCK`, 최신성 FRESH. api 로그에 제공자 호출·키 흔적 없음(검색 0건), worker ERROR 0건. api·admin만 다시 만든 뒤에도 web 프록시가 401·200을 정상 응답.

### 실패했다가 고친 것

- **멱등키 동시 요청 교착(AT-54):** 없는 키를 먼저 DELETE한 뒤 INSERT하는 순서 때문에 동시 요청 6건 중 5건이 교착으로 500. INSERT IGNORE 한 문장 + 공유 잠금 읽기로 바꿈.
- **저장 시각 반올림:** DATETIME(6)이 나노초를 반올림해 방금 받은 가격이 "평가 시각보다 미래"로 판정돼 평가에서 빠짐. 모든 저장 시각을 마이크로초로 잘라 저장.
- **큐 claim이 다른 대상까지 잠금(AT-65):** 정렬이 들어간 `FOR UPDATE SKIP LOCKED`가 훑은 행을 전부 잠가 두 번째 워커가 아무것도 못 가져감. 후보를 고른 뒤 기본키로 하나씩 잠그도록 바꿈.
- **같은 종목에 유효한 제공자 매핑이 둘이면 두 번 받음:** 대상 조회가 종목당 한 줄만 돌려주도록 고침(테스트 fixture와 seed가 같은 종목을 각각 매핑하면서 드러남).
- **테스트가 셸 환경변수에 영향받음:** `.env`를 export한 셸에서 돌리면 seed·migrate·worker 테스트 일부가 그 DB 계정으로 접속하려다 실패. 접속 정보를 실행 인수로 주도록 고침.
- **web 프록시 502:** api·admin 컨테이너를 다시 만들면 nginx가 예전 주소로 보내 502. Docker 내부 DNS로 다시 찾게 고침.
- **E2E 가정 오류:** 새 사용자의 보유가 처음엔 "계산 불가"일 것이라고 가정했으나, 가격은 전 사용자 공유라 이미 받은 가격이 있으면 바로 평가됨. 그 단정을 뺐다.

### 미실행

| 항목 | 이유 |
|---|---|
| AT-40 | 평가 스냅샷이 없다. M3 |
| 거래 입력 뒤 재계산 요청, PRICE_SYNC 뒤 재계산·라벨 요청 | 포트폴리오·라벨이 없다. M3·M4 |
| PORTFOLIO 범위 시세 갱신 | M3(지금은 400) |
| HOUSEKEEPING 스케줄 작업 | 미구현(보유 검증·재생성 유스케이스는 테스트됨) |
| SLOW_RESPONSE·DELISTED_INSTRUMENT·UNKNOWN_INSTRUMENT 전용 인수 테스트 | 시나리오 구현만 있음. SLOW는 동시성 테스트에서 지연 용도로만 사용 |
| 워커 프로세스를 실제로 강제 종료하는 테스트 | 임대 만료로 흉내 냄(다른 워커 ID로 claim 후 시각을 돌림). STARTED로 남은 Batch 실행의 `recover` 경로는 실행해 보지 못함 |
| 성능 측정(ARCH 7장) | M6 |
| 실제 시세 제공자 | M7 |
| `scripts/run.bat`의 실패 안내 문구 | 단독 실행 확인이 중단됨 |
