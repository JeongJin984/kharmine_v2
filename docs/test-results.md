# 테스트 실행 결과

## 2026-12-22 M0

환경: Windows 11, Docker 29.7.2, 호스트 JDK 26.0.2(Gradle 실행) + 툴체인 JDK 21(컴파일·테스트), Node 24.20.0.

### 실행한 명령

```bash
./scripts/dev/dev-init.sh
docker compose --profile dev up --build -d --wait
./scripts/dev/verify.sh --compose      # 종료 코드 0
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
| `scripts/dev/reset-dev-data.sh` | 데이터를 지우는 스크립트라 실행하지 않음(문법 검사만) |
| `scripts/dev/dev-init.sh`의 CRLF 체크아웃 경로 | LF 파일로만 실행함 |
| 호스팅 CI | CI 플랫폼 미정 |
| 포맷·정적 검사 단계 | 도구 미정. 컴파일 경고는 `-Xlint:all -Werror`로 실패 처리 |

## 2026-12-22 M1

환경은 M0와 같다. 추가로 Playwright 1.66.1(Chromium).

### 실행한 명령

```bash
./scripts/dev/dev-init.sh                         # 기존 .env에 새 항목 3개만 덧붙임
docker compose --profile dev down --volumes   # DB 계정 권한 방식이 바뀌어 로컬 볼륨을 새로 만듦
./scripts/dev/run.sh up --build
./scripts/dev/verify.sh --compose                 # 종료 코드 0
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
| `scripts/dev/bootstrap-dev-user.sh`의 대화형 입력 | 터미널 입력이 필요하다. 스크립트가 부르는 컨테이너 명령은 같은 환경변수로 직접 실행해 확인했다 |
| `scripts/dev/run.bat`의 새 `.env` 항목 덧붙이기 | 구현하지 않았다. 기존 `.env`에 새 항목을 덧붙이는 것은 `dev-init.sh`만 한다 |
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
./scripts/dev/run.sh up --build
./scripts/dev/verify.sh --compose      # 종료 코드 0 (마지막 실행)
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
| `scripts/dev/run.bat`의 실패 안내 문구 | 단독 실행 확인이 중단됨 |

## 2026-12-22 M3

환경은 M2와 같다. 추가로 S3 호환 컨테이너 `chrislusf/seaweedfs:4.59`(Testcontainers·Compose 같은 태그).

### 실행한 명령

```bash
./scripts/dev/run.sh up --build        # 기존 로컬 DB를 제자리에서 업그레이드(마이그레이션 20개: V0047~V0066)
./scripts/dev/verify.sh --compose      # 종료 코드 0 (마지막 실행)
cd backend && ./gradlew check
cd frontend && npx vitest run && npm run build && npx playwright test
```

### 통과

- **백엔드 `./gradlew check`: 224건, 실패 0, 건너뜀 0** (common 87, core 117, admin 10, worker 10). M2의 164건은 그대로 통과한다.
  - `PortfolioValuationTest` 14건: fixture 45/25/20/10·+5/−5/0/0(AT-19), 경계값 IN_BAND(AT-20), 목표만·보유만(AT-22), 누락(AT-26), STALE→UNVERIFIED(AT-27), ZERO_VALUE(AT-28), 미지원 종목 제외(AT-79), 합계 정확히 100(AT-18), 속성 2건(비중 합 ≈ 100, 배정 + 미배정 = 전체).
  - `ReportRulesTest` 5건, `TagRulesTest` 3건: 목차·anchor·읽기 시간·발행 검증(AT-69·70), 태그 정규화(AT-75).
  - `PortfolioAcceptanceIT` 25건(실제 MySQL·HTTP): AT-15, 16, 17, 18, 19, 21, 22, 23, 24, 26, 27, 28, 29, 40, 45, 58, 68, 69, 70, 77(계획 발행), 79, 80, 보관·한도·계좌 보관 시 배정 종료·점검 기록.
  - `ReportAcceptanceIT` 8건: AT-71, 72, 73, 74, 75, 76, 77, 78.
  - `S3ReportBodyStoreIT` 5건(SeaweedFS 컨테이너, 운영과 같은 클라이언트 설정): 저장·조회·메타데이터, 같은 키 덮어쓰기 거부, 모든 버전 삭제, 없는 파일과 저장소 장애 구분, 잘못된 자격 증명.
  - `EmptyDatabaseMigrationIT`·`UpgradeFromPreviousSchemaIT`·`RuntimeGrantsIT`·`ArchitectureTest`: 새 테이블 포함 통과.
- **프런트 Vitest: 32건** (M2 20건 + `SafeMarkdown.test.tsx` 7건(AT-25: 원시 HTML·script·iframe·이벤트 핸들러·`javascript:`·외부 이미지, 제목 id) + `PortfolioScreens.test.tsx` 5건). `tsc --noEmit`, `vite build` 통과.
- **Playwright: 4건** (`auth` 2, `ledger` 1, `portfolio` 1). `portfolio.spec.ts`는 거래 입력 → 포트폴리오 → 배정 → 합계 95% 발행 거절 → 미리보기 → 발행 → 뷰어(스크립트·위험한 링크 무력화, 목차 이동) → 현재 45/25/20/10·이탈 +5/−5/0/0 → 추가 리포트 발행 → 태그 필터가 주소에 남음 → 전체 리포트·태그 관리까지 실제 스택(MySQL·worker·SeaweedFS)에서 확인한다.
- **`verify.sh --compose`: Compose 확인 11건 OK.**
- **변이 검사(고친 뒤 원복):** 포인터 비교 제거 → AT-40 실패 / keyset 비교를 `>=`로 → AT-76 실패 / 해시 검증 제거 → AT-77 두 건 실패. 네 건 모두 테스트가 잡았다.
- **떠 있는 스택에서 직접 확인(프록시 경유, 데모 사용자 A):** 로그인 201 → `PORTFOLIO` 범위 갱신 202 → 총액 10,000,000 KRW, COMPLETE·FRESH·MOCK, 현재 45/25/20/10, 이탈 +5/−5/0/0, 허용 초과 2건, 스냅샷 있음. 투자 논리 리포트 200(`ETag: "plan-v1"`, `Cache-Control: no-store, private`), 리포트 목록 고정 카드 + 1건, 본문 조회 200, 비로그인 401. api·worker 로그 ERROR 0건, api 로그에 제공자 호출 0건. `report_object` 전부 ATTACHED, `PORTFOLIO_RECALCULATE` 전부 SUCCEEDED, 스케줄 3개 등록.

### 실패했다가 고친 것

- **버전 관리 버킷에서 삭제 후 삭제 표시가 남음**(`S3ReportBodyStoreIT`가 잡음): 버전을 모두 지운 뒤 버전 없는 삭제를 한 번 더 해서 새 삭제 표시가 생겼다. 버전을 지정한 삭제만 하도록 고쳤다.
- **발행 실패 문구가 사라짐**(Playwright가 잡음): 저장은 되고 발행만 거절되면 초안을 다시 읽으며 폼이 새로 열려 오류가 지워졌다. 오류 문구를 폼 위에 두도록 고쳤다(계획·리포트 편집 화면 모두).
- **현금 항목 이름이 화면과 서버에서 달랐음**(`KRW 현금` / `현금 (KRW)`): 서버 문구로 맞췄다.
- Markdown 링크 검사·뷰어 검사의 단언이 화면의 안내 문구까지 잡은 것 두 건은 테스트 쪽을 고쳤다(렌더러 동작은 처음부터 맞았다).

### 미실행

| 항목 | 이유 |
|---|---|
| 실제 AWS S3 버킷에서의 발행·조회·삭제 | 로컬·테스트는 S3 호환 컨테이너만 쓴다(TEST 6장). 실제 버킷은 운영 전 별도 승인 환경에서 정책·암호화·퍼블릭 차단과 함께 확인한다 |
| REPORT_STORAGE_GC를 큐 → Spring Batch 잡으로 돌리는 경로 | 정리 로직(`ReportObjects.collectGarbage`)은 AT-77·78로 확인했지만, 04:00 스케줄이 잡을 실제로 띄우는 것은 실행해 보지 않았다 |
| 탈퇴 시 스냅샷 금액 비우기(`USER_WITHDRAWN`)·리포트 파일 정리 (AT-78의 탈퇴 부분, AT-80의 탈퇴 부분) | 탈퇴(AUTH-07) 자체가 아직 없다 |
| 미지원 종목의 "고비중 라벨 보류"(AT-79 끝부분) | 라벨은 M4 |
| 인쇄 레이아웃의 실제 출력 | 인쇄용 CSS는 넣었지만 브라우저 인쇄 결과를 눈으로 확인하지 않았다 |
| 좁은 화면(360px)·키보드만으로의 조작 점검 | 따로 점검하지 않았다 |
| `LS_SEC` 실제 시세 | M7 (운영자 키·약관 확인 필요) |

## 2026-12-22 M4

환경은 M3와 같다.

### 실행한 명령

```bash
./scripts/dev/run.sh up --build        # 기존 로컬 DB를 제자리에서 업그레이드(V0067~V0073)
./scripts/dev/verify.sh --compose      # 종료 코드 0 (마지막 실행)
cd backend && ./gradlew check
cd frontend && npx vitest run && npm run build && npx playwright test
```

### 통과

- **백엔드 `./gradlew check`: 237건, 실패 0, 건너뜀 0** (common 93, core 124, admin 10, worker 10). M3의 224건은 그대로 통과한다.
  - `BadgeRulesTest` 6건: 보유 중·고비중 자격(경계 20%, 여러 계좌 합산), 전체 범위가 COMPLETE·FRESH가 아니거나 제외 종목이 있으면 고비중 보류(AT-79의 라벨 부분), 문구에 "본인 입력"·금지 표현 없음·데모 표시(AT-49), 응답 시점 재검사 조건(AT-48), 커뮤니티 입력 규칙.
  - `CommunityAcceptanceIT` 7건(실제 MySQL·HTTP): AT-46, 47, 48, 49, 50, 51과 피드·검색·신고 중복·차단·숨김·횟수 제한·페이지.
- **프런트 Vitest: 35건** (M3 32건 + `CommunityScreens.test.tsx` 3건). `tsc --noEmit`, `vite build` 통과.
- **Playwright: 5건** (`auth` 2, `ledger` 1, `portfolio` 1, `community` 1). `community.spec.ts`는 회원 두 명으로 보유 입력 → 라벨 공개 켜기 → 종목 글(본문 스크립트 무력화) → 다른 회원이 목록·상세에서 라벨 확인 → 댓글 → 신고 → 차단(목록에서 사라짐) → 차단 해제 → 작성자가 공개를 끄면 라벨이 사라짐까지 실제 스택에서 확인한다.
- **`verify.sh --compose`: Compose 확인 11건 OK.** api·worker 로그 ERROR 0건.
- **변이 검사(고친 뒤 원복):** 응답 시점 라벨 검사를 항상 통과로 → AT-48 실패 / 작성자 검사 제거 → AT-46 실패.

### 실패했다가 고친 것

- **라벨·종목 글 조회가 500**(`CommunityAcceptanceIT` 6건이 잡음): 계정 상태 컬럼 이름을 잘못 썼다(`status` → `account_status`).
- **편집 화면이 입력 중인 내용을 덮어씀**(Playwright가 잡음): 발행이 거절되면 서버 초안을 다시 읽으며 폼이 새로 열렸고, 그 순간 입력한 값이 사라질 수 있었다. 계획·리포트·라벨 설정 폼이 자기 상태(저장된 버전 포함)를 스스로 지니도록 바꿨다. 저장 성공 문구가 사라지던 것도 같은 원인이었다.
- 같은 시각에 쓴 댓글·글의 순서를 단정한 테스트 두 곳은 테스트 시계를 조금씩 흘려 고쳤다(테스트 시계가 멈춰 있어서 생긴 일).

### 미실행

| 항목 | 이유 |
|---|---|
| 데모 커뮤니티 글 seed를 실제 스택에서 만드는 것 | 로컬 DB에 E2E가 남긴 글이 이미 있어 seed가 건너뛰었다("already has posts"). `SeedProfileIT`(빈 DB)는 통과했지만 그 테스트가 글 생성 여부를 따로 단언하지는 않는다 |
| 운영자 숨김·신고 처리·커뮤니티 제한 걸기 | 어드민 화면(M5). 테스트는 DB 값을 직접 바꿔 읽기 규칙만 확인했다 |
| 탈퇴 시 라벨 숨김 (AT-60) | 탈퇴(AUTH-07)가 아직 없다. M6 필수 AT다 |
| 전체 API 누출 스캔 (AT-59) | M6. 커뮤니티 응답은 AT-51로 확인했다 |
| 실제 시세(LIVE)로 계산한 라벨에 데모 표시가 없는 것 | 단위 테스트로만 확인했다. 실제 시세는 M7 |
| 좁은 화면·키보드만으로의 조작 점검 | 따로 점검하지 않았다 |

## 2026-12-22 M5

환경은 M4와 같다.

### 실행한 명령

```bash
cd backend && ./gradlew check
cd frontend && npm run typecheck && npm test && npm run build
cd frontend && npm run e2e         # 떠 있는 스택 대상. 1건 실패, 1건 건너뜀 → 아래
cd frontend && npx playwright test e2e/ledger.spec.ts e2e/admin.spec.ts   # 고친 뒤 재실행
```

### 통과

- **백엔드 `./gradlew check`: 257건, 실패 0, 건너뜀 0** (common 93, core 124, admin 25, worker 15). 어드민 필수 AT 44, 52, 61, 62와 워커 종료·중복 실행·시세 키 만료 테스트가 들어 있다.
- **프런트 Vitest: 39건.** `tsc --noEmit`, `vite build` 통과(청크 크기 경고 있음).
- **Playwright: 6건** (`auth` 2, `ledger` 1, `portfolio` 1, `community` 1, `admin` 1). 4건은 전체 실행에서, `ledger`·`admin`은 고친 뒤 따로 돌려 통과했다.

### 실패했다가 고친 것

- `ledger.spec.ts`가 대시보드의 옛 문구 `합계 1,000,000원`을 찾고 있었다(화면 디자인 변경으로 문구가 바뀜). 화면 값은 맞았다. 금액 단언은 그대로 두고 찾는 위치를 `전체 자산 요약` 영역으로 바꿨다.
- `admin.spec.ts`는 `E2E_ADMIN_*`가 없으면 조용히 건너뛰었다. `verify.sh --compose`가 `.env`의 `BOOTSTRAP_ADMIN_*`를 넘기고, 비어 있으면 미실행이라고 알린다.

### 미실행

| 항목 | 이유 |
|---|---|
| 재시작의 브라우저 E2E | 실패 작업을 실제 스택에서 결정적으로 만들기 어렵다. AT-44는 worker 통합 테스트로 확인 |
| Runbook의 비상 SQL | 운영 DB가 없다 |
| Prometheus형 지표 내보내기 | 구현하지 않음(ADR 0014-13, 확인 필요) |

## 2026-12-22 M6

환경은 M5와 같다. 검사 도구 gitleaks 8.30.1, osv-scanner 2.7.1(컨테이너).

### 실행한 명령

```bash
cd backend && ./gradlew check --parallel --continue
cd frontend && npm run typecheck && npm test && npm run build && npm audit --audit-level=high
./scripts/dev/scan.sh
# 새로 clone한 폴더, 빈 볼륨, 다른 포트의 격리 스택에서 README 순서대로
./scripts/dev/dev-init.sh && ./scripts/dev/run.sh up --build
cd frontend && npx playwright test
./scripts/dev/perf/run.sh seed ; ./scripts/dev/perf/run.sh explain ; ./scripts/dev/perf/run.sh load
```

`verify.sh`를 한 번에 돌리지는 않았다. 안에 든 단계를 위 명령으로 나눠 돌렸다.

### 통과

- **백엔드: 293건, 실패 0, 건너뜀 0** (common 114, core 133, admin 25, worker 21). AT-01~80 모두 이름이 붙은 테스트가 있다.
- **API 계약:** 코드의 엔드포인트 = `KHARMINE_REST_API.md` 표 = `docs/openapi.yaml`. core 통합 테스트의 모든 응답이 yaml과 맞는다. API를 바꾼 뒤 yaml을 다시 만드는 명령은 README 5장.
- **프런트:** Vitest 44건, `tsc`, `vite build`(청크 크기 경고 있음), `npm audit` 0건.
- **Playwright 7건:** 인증 2, 원장, 포트폴리오, 커뮤니티, 설정(정정·이름 변경·계좌 삭제·탈퇴), 어드민.
- **비밀값 0건**(git 이력 전체와 미커밋 변경), **앱 의존성 취약점 0건.** 두 도구가 나쁜 입력을 잡는지도 확인했다. 가짜 테스트 값 1건은 `.gitleaksignore`에 이유와 함께 적었다.
- **운영 시작 차단:** 실제 이미지를 `APP_ENV=prod`로 실행하면 막힌 항목 7개를 나열하고 끝난다.
- **지표:** 컨테이너 안 9090에서만 나온다. 웹 경유는 화면 HTML, api 포트는 401.

### 성능 (ARCH 7장)

- **환경:** Windows 11 Docker Desktop, 컨테이너 합계 4 vCPU(mysql 2, api 1.25, worker 0.5, web 0.25), 메모리 상한 합계 약 5.8 GiB. 어드민은 끄고 쟀다. 부하 도구는 같은 컴퓨터의 다른 코어에서 돈다.
- **데이터:** 사용자 100, 계좌 500, 거래 100만, 종목 2,000 (`scripts/dev/perf/seed.sql`).
- **부하:** 동시 20명이 쉬지 않고 화면 20여 종을 차례로 연다. 화면을 열 때마다 시세 갱신을 요청한다.

| | 요청 | 오류 | 가장 느린 조회의 p95 | 목표 |
|---|---:|---:|---|---|
| DB·앱 재시작 직후 | 2,520건, 34초 | 0% | 735 ms (`GET /posts?q`) | 1초, 1% 미만 |
| 이어서(캐시 있음) | 5,040건, 47초 | 0% | 587 ms (`GET /posts?q`) | 〃 |

주요 화면의 p95(재시작 직후 / 캐시 있음, ms): 자산 604 / 296, 거래 목록 650 / 543, 포트폴리오 상세 416 / 276, 배정 401 / 234, 리포트 392 / 243. 쿼리별 분석은 `docs/query-plans.md`.

- 부하 중 재계산 작업이 쌓인다(끝난 직후 576~940건). 시세 갱신 하나가 그 종목을 가진 포트폴리오 전부의 재계산을 부르기 때문이다. 화면 갱신이 먼저 처리되고 조회는 저장된 가격으로 바로 계산하므로 화면에는 영향이 없고, 평가 이력이 늦게 쌓인다.

### 실패했다가 고친 것

- **동시 로그인 20건에 api가 메모리 부족으로 멈춤**(부하 준비 중 발견): 비밀번호 계산 한 번이 64 MiB다. 동시 계산을 2개로 묶고 넘치면 429를 준다. 같은 조건에서 서버 오류 0건(ADR 0016-4·5).
- **자산을 배정한 직후 평가가 "계산 불가"로 남음**(빈 스택의 E2E가 발견): 10초 안의 화면 열기 요청을 합치면서 새로 필요한 종목을 버렸다. 실패하는 테스트를 먼저 쓰고 고쳤다(AT-66, ADR 0016-6).
- **배정 목록 p95 1,088 ms**(목표 초과): 행마다 조회하던 것을 한 번에 읽어 401 ms.
- **어드민 사용자 목록 한 쪽 약 2.5초**(EXPLAIN으로 계산), 보유 조회의 전체 스캔: 인덱스 V0077·V0078.
- **로그에 닉네임이 남음**(AT-59 스캔이 발견): Hibernate의 JDBC 오류 로그를 껐다.
- 같은 신고를 다시 하면 200인데 스펙 표에는 201만 있었다(계약 검사가 발견). 표에 적었다.
- `AdminOperationsIT`의 세션 화면 테스트가 전체 실행에서 한 번 실패했다. 무작위 닉네임과 다른 테스트가 남긴 세션 때문에 대상이 둘째 쪽으로 밀린 것이다. 테스트가 시작할 때 남은 세션을 지우게 했다. 단언은 그대로다.
- E2E 선택자 두 곳: 거래 목록에 종목 이름이 생기면서 같은 이름의 칸이 둘이 됐다.
- `auth.spec.ts`가 막 뜬 스택에서 한 번 시간 초과됐다. 가입 화면으로 바뀌기 전에 로그인 화면의 이메일 칸을 채웠다. 가입 화면의 제목을 기다린 뒤 입력하게 했다.

### 미실행

| 항목 | 이유 |
|---|---|
| 다른 컴퓨터에서 README 재현 | 같은 컴퓨터의 새 clone과 빈 볼륨으로만 확인했다. Docker 빌드 캐시가 남아 있었다 |
| 관리자 화면의 부하 | 목표가 조회 API뿐이다. 사용자 목록만 EXPLAIN으로 봤다 |
| admin·worker 이미지의 OS 취약점 | Ubuntu DB를 읽는 데 오래 걸려 시간 초과. api와 같은 베이스 이미지다 |
| 라이선스 검토, 외부 침투 테스트, 백업 복구 연습 | P1·출시 게이트(GATE-10·12) |
| 호스팅 CI | 플랫폼 미정 |
| 실제 시세 | M7 |

## 2026-12-28 M7 (진행 중)

### 실행한 명령

```bash
cd backend && ./gradlew check --parallel --continue   # 실패 1건 → 고친 뒤 ./gradlew :worker:test
./scripts/dev/backup/verify-restore.sh                     # 격리 스택, 데모 데이터
cd frontend && npx playwright test                     # 격리 스택, MOCK
```

### 통과

- **어댑터(가짜 서버):** 요청 모양, 토큰 재발급·07시 만료, 키 거부, 한도 초과, 부분 실패, 0원·다른 종목 거부, 환율, 종목 목록, 해외 차단.
- **제공자 전환:** 모의 가격·환율이 최신 값에서 내려가고 종목 동기화를 한 번만 요청한다.
- **가짜 키로 실제 서버 연결:** `PROVIDER_AUTH_FAILED`로 끝나고, 키가 컨테이너 환경변수·네 서비스 로그·DB 덤프에 0건. 빈 키는 `run.sh`가 띄우기 전에 막는다.
- **백업 복구:** 테이블 73개의 구조·내용이 백업과 같다.
- **Playwright 7건**(LS_SEC에서 MOCK으로 되돌린 뒤).

### 실패했다가 고친 것

- `WorkerAcceptanceIT` 1건: 새 테스트가 공용 DB에 `MOCK:` 코드를 남겼다. 다른 코드를 쓰게 했다. 고친 뒤 worker 테스트를 전부 다시 돌려 통과했다.

### 미실행

| 항목 | 이유 |
|---|---|
| 휴장일·실제 한도 초과 응답 | 확인한 날이 거래일이고 한도를 넘기지 않았다 |

### 관리자 MFA (2026-12-28)

- `./gradlew check --parallel --continue`: common 151, core 133, admin 33, worker 23, 합계 340건 통과. 실패·건너뜀 0.
- `AdminMfaIT`: 비밀번호만으로는 화면·변경 모두 차단, 등록, 코드 재사용 거부, 횟수 제한, 복구 코드 1회, 다시 등록, 다른 관리자의 초기화.
- Playwright 7건 통과(격리 스택, `ADMIN_MFA_REQUIRED=false`).
- `ADMIN_MFA_REQUIRED=true`로 다시 띄워 실제 브라우저로 등록·재로그인·복구 코드 사용을 확인했다. 콘솔 오류 0건, 암호화 키가 컨테이너 환경변수·로그에 0건. 이 흐름은 일회용 스크립트로 확인했고 E2E 모음에는 없다.
- `verify-restore.sh` 통과(테이블 75개), `scan.sh` 0건.
- 실제 휴대폰 인증 앱으로 QR 코드를 찍는 것은 **미실행**. QR 내용은 `QrCodeTest`가 다시 읽어 확인했다.

### 실제 LS 서버 (2026-12-28, 거래일)

- `./scripts/dev/live-contract.sh`: 처음 4건 중 환율 1건 실패(위안 응답의 고시일이 빈 값). 원화 직접 고시로 바꾼 뒤 4건 통과.
- 격리 스택을 `LS_SEC`·나스닥 켬으로 띄워 확인: 종목 동기화 완료, 브라우저에서 국내·나스닥 종목을 입력해 실제 가격과 원화 평가액 표시, 데모 배너 없음, 키가 네 서비스 로그에 0건.
- 휴장일 문구: 환율 고시일을 DB에서 12월 24일로 바꿔 "최신"과 고시일 문구가 함께 나오는 것을 확인했다.
- 이 확인 중 찾은 문제: 종목 검색에서 코드가 같은 종목이 뒤로 밀렸고, 소문자로는 코드를 찾지 못했다. 둘 다 고치고 `LedgerRulesIT`에 넣었다.
- Vitest 46건, typecheck, build 통과.
- **미실행:** 실제 휴장일의 응답, 실제 한도 초과 응답, 보유 종목이 많을 때의 전체 갱신 시간.
- 마지막 코드로 백엔드 342건 통과, 실패·건너뜀 0. `scan.sh` 0건.
- Playwright: 처음부터 `MOCK`인 새 스택에서 7건 통과. `LS_SEC`로 만든 DB를 `MOCK`으로 바꾼 직후에는 데모 종목이 없어 3건 실패했다(ADR 0017 영향).

### 데모 데이터 제거 (2026-12-28, ADR 0019)

- `./gradlew check --parallel --continue`: 통과.
- Playwright: 빈 `MOCK` 스택에서 7건 통과. 그 전 실행에서 어드민 1건이 실패했다. 데모 사용자의 보유에 기대던 테스트라, 필요한 보유를 직접 만들게 고쳤다.
- `LS_SEC`로 만든 DB를 `MOCK`으로 한 번 바꿔 띄우면 가상 종목 4개가 들어오는 것을 확인했다.

### 계좌 불러오기 (2026-12-28, ADR 0020)

- `./gradlew check --parallel --continue`: 353건 통과, 실패·건너뜀 0. 새 테스트는 `LsSecAccountReaderTest`(가짜 LS 서버), `AccountImportIT`(가짜 증권사, DB의 모든 문자열 컬럼에서 키 검색), `ProductionReadinessGuardTest`.
- Vitest 49건, typecheck, build 통과.
- Playwright: 격리 `MOCK` 스택에서 8건 통과. 불러오기 E2E는 증권사 응답만 브라우저에서 가짜로 바꾸고 저장은 실제 서버로 한다.
- 지어낸 키로 실제 LS 서버를 한 번 불렀다(일회용 스크립트): "키를 받아들이지 않았습니다"가 나오고, 키는 api·web·worker·admin·mysql 로그에 0건.
- **미실행:** 실제 계좌의 잔고 조회. 시세용으로 받은 운영자 키로 개인 잔고를 읽지 않았다. 따라서 `t0424`·`COSOQ00201`의 실제 응답은 공식 명세로만 맞췄다.
- 예상 구성 수정 화면 추가 뒤(2026-12-28): Vitest 51건, typecheck, Playwright 8건(격리 `MOCK` 스택) 통과. 백엔드 코드는 바뀌지 않아 다시 돌리지 않았다.
- 수량 0인 자산 숨김(2026-12-28): 백엔드 전체 실행에서 `OpenApiContractIT`만 실패(설명을 고쳐 `openapi.yaml`이 뒤처짐). 다시 만든 뒤 통과. Vitest 52건, Playwright 8건 통과.
- 마이너스 현금 거부·거래 입력 현재가(2026-12-28, ADR 0021): `./gradlew check` 361건, Vitest 58건, typecheck, Playwright 8건(격리 `MOCK` 스택) 통과. 입금 없이 매수하던 기존 테스트 4개의 준비 데이터를 새 규칙에 맞게 바꿨다.
- 일부 배정(2026-12-28, ADR 0022): `./gradlew check --parallel --continue` 361건(실제 LS 서버 계약 테스트 제외) 통과, 실패·건너뜀 0. Vitest 60건, typecheck 통과. Playwright(격리 `MOCK` 스택)는 전체 실행에서 8건 통과, 새 `partial-allocation.spec.ts`는 테스트의 선택자 문제로 실패해 고친 뒤 단독으로 통과했다. 9건을 한 번에 다시 돌리지는 않았다.
- 포트폴리오에서 종목 추가·매수·입금 기록, 통화 구분(2026-12-28, ADR 0023): `./gradlew check --parallel --continue` 364건, Vitest 63건, typecheck, Playwright 10건(격리 `MOCK` 스택, 한 번에) 통과. 첫 E2E 실행에서 2건이 실패했다: 새 테스트의 종목 이름이 틀렸고, 보유보다 많은 수량이 오류 대신 모달로 바뀐 것을 기존 테스트에 반영하지 않았다. 마지막 E2E 뒤에는 배정 화면 안내 문구만 바꿨다.
- **미실행:** 실제 LS 시세·환율로 모달을 여는 것.
- 종목 추가를 개요에서 빼고 배정 화면에만 둠(2026-12-28): Vitest 63건, typecheck, Playwright 10건(격리 `MOCK` 스택) 통과. 백엔드 코드는 바뀌지 않아 다시 돌리지 않았다.
- 포트폴리오·종목별 수익률(2026-12-28, ADR 0024): `./gradlew check --parallel --continue` 372건(실패·건너뜀 0), Vitest 64건, typecheck, Playwright 10건(격리 `MOCK` 스택) 통과. 배정이 있는 V0081 DB를 V0082로 올려 활성 배정에 자산의 평균 단가가 들어가는 것을 확인했다. 그 뒤에는 손익 0의 부호 표시만 바꿨다.
- **미실행:** 실제 LS 시세·환율로 수익률을 보는 것.
- 이동평균 단가, 목록 수익률(2026-12-28, ADR 0025): `./gradlew check --parallel --continue` 374건(실패·건너뜀 0), Vitest 65건, typecheck, Playwright 10건(격리 `MOCK` 스택) 통과. V0082 DB의 평균 단가를 일부러 틀리게 바꾼 뒤 V0083으로 올려 자산과 배정이 다시 계산되는 것을 확인했다.
- **미실행:** 실제 LS 시세로 목록 수익률을 보는 것.
- 자산·계좌 화면의 평단가와 수익률(2026-12-28, AT-94): `./gradlew check --parallel --continue` 375건(실패·건너뜀 0), Vitest 66건, typecheck, Playwright 10건(격리 `MOCK` 스택) 통과. **미실행:** 실제 LS 시세로 보는 것.
- 투자 논리·계획의 목표 비중 편집 정리(2026-12-29, S09): typecheck, Vitest 67건, Playwright 10건(격리 `MOCK` 스택) 통과, 넓은 화면·390px 화면을 캡처로 확인. 백엔드는 바뀐 것이 없어 **미실행**.
- 기본 허용 이탈폭을 종목·현금 추가와 한 줄로(2026-12-29, S09): typecheck, Vitest 67건, Playwright 10건(격리 `MOCK` 스택) 통과, 1280·700·390px 화면을 캡처로 확인. 백엔드는 바뀐 것이 없어 **미실행**.
- 매수할 계좌 고르기(2026-12-29, AT-95)와 실물 계좌 연동하기 버튼·안내(S21): `./gradlew check --parallel --continue` 376건(실패·건너뜀 0), Vitest 68건, typecheck, Playwright 11건(격리 `MOCK` 스택) 통과, 화면을 캡처로 확인. **미실행:** 실제 LS 계좌 잔고 읽기.
- 실물·가상 구분과 섞기 금지(2026-12-29, AT-96, ADR 0027): `./gradlew check --parallel --continue` 377건(실패·건너뜀 0), Vitest 71건, typecheck, Playwright 11건(격리 `MOCK` 스택) 통과, 화면을 캡처로 확인. V0084의 옛 계좌 알아보기는 AT-96에서 그 SQL을 다시 실행해 확인했다. 데이터가 있는 V0083 DB를 백업한 뒤 V0084로 올려 행 수가 그대로이고 직접 만든 계좌가 가상이 되는 것을 확인했다. **미실행:** 실제 LS 계좌 잔고 읽기.
- 배정 화면의 계좌별 수량, 수량 변경과 매도(2026-12-29, AT-97, ADR 0028): `./gradlew check --parallel --continue` 378건(실패·건너뜀 0), Vitest 77건, typecheck 통과. Playwright 11건(격리 `MOCK` 스택): 첫 실행에서 10건 통과, 1건은 옛 표시를 기대한 문장이라 고친 뒤 관련 3건을 다시 돌려 통과. 화면을 캡처로 확인. **미실행:** 실제 LS 시세로 보는 것.
- 수량을 줄일 때 `미배정으로 전환` 버튼(2026-12-29, S08): typecheck, Vitest 77건, Playwright 11건(격리 `MOCK` 스택) 통과, 화면을 캡처로 확인. 백엔드는 바뀐 것이 없어 **미실행**.
- 리포트 공개, 내 리포트, 프로필 메뉴(2026-12-29, AT-98·99, ADR 0029): `./gradlew check --parallel --continue` 380건(실패·건너뜀 0), Vitest 80건, typecheck 통과. Playwright 11건(격리 `MOCK` 스택): 첫 실행에서 10건 통과, 1건은 테스트의 선택자가 틀려 고쳤고, 배치를 고친 뒤 11건을 모두 다시 돌려 통과. 화면을 캡처로 확인(좁은 화면은 리포트 목록만). **미실행:** 데이터가 있는 DB를 V0085로 올리는 것, 공개 리포트가 많을 때의 검색 속도.
- 운영자의 공개 리포트 숨김·풀기(2026-12-29, AT-100, ADR 0029): `./gradlew check --parallel --continue` 381건(실패·건너뜀 0), Vitest 81건, typecheck, Playwright 11건(격리 `MOCK` 스택) 통과, 어드민 화면을 캡처로 확인.
- 커뮤니티 `글쓰기` 버튼을 제목 옆으로, 검색 한 줄 정렬(2026-12-29, S11): typecheck, Vitest 81건, Playwright 11건(격리 `MOCK` 스택) 통과. 좁은 화면(390px)만 캡처로 확인했고, 넓은 화면은 캡처가 이동 전에 찍혀 **미확인**. 백엔드는 바뀐 것이 없어 **미실행**.
- 커뮤니티 게시판을 태그로, 태그 검색 자동 완성(2026-12-29, AT-101, ADR 0030, V0087): `./gradlew check --parallel --continue` 383건(실패·건너뜀 0), Vitest 84건, typecheck, Playwright 11건(격리 `MOCK` 스택) 통과. 그 뒤 태그 간격 CSS만 고쳐 관련 브라우저 테스트(커뮤니티·포트폴리오)를 다시 통과. 커뮤니티 목록(1280px)·글쓰기·리포트 화면을 캡처로 확인(앞 항목에서 미확인이던 넓은 화면 포함). 성능 스크립트(`scripts/dev/perf`)는 새 스키마에 맞춰 고쳤으나 **미실행**.
- 시험 계정으로 써 보며 찾은 화면 8가지 수정(2026-12-29: 표시 반올림, 휴대폰 너비 넘침, 계획 합계, 배정 안내·용어, 입금 선택 버튼, 첫 화면 문구, 오타·줄바꿈): typecheck, Vitest 85건, Playwright 11건(격리 `MOCK` 스택) 통과. 백엔드는 바뀐 것이 없어 **미실행**.
- 배정 화면에서 수량 0인 자산 숨김(2026-12-29, S08): typecheck, Vitest 85건, Playwright 11건(격리 `MOCK` 스택) 통과. 백엔드는 바뀐 것이 없어 **미실행**.
- 자산 메뉴에서 수량 0인 항목 숨김(2026-12-29, S04): typecheck, Vitest 86건, Playwright 11건(격리 `MOCK` 스택) 통과. 백엔드는 바뀐 것이 없어 **미실행**.
- 새 리포트 화면의 취소를 버튼으로 변경(2026-12-29, S17): typecheck, Vitest 86건 통과. Playwright(격리 `MOCK` 스택) 10건 통과·1건 실패(`portfolio.spec.ts`, 어드민 화면 캡처 중 브라우저 프로토콜 오류), 그 테스트만 두 번 다시 돌려 모두 통과. 백엔드는 바뀐 것이 없어 **미실행**.
- 커뮤니티 글쓰기 화면의 취소를 버튼으로 변경(2026-12-29, S12): typecheck, Vitest 86건, Playwright 11건(격리 `MOCK` 스택) 통과. 백엔드는 바뀐 것이 없어 **미실행**.
- 권하는 태그 버튼(`#분석 태그 붙이기` 등) 제거(2026-12-29, S12·S17, ADR 0030): typecheck, Vitest 86건, Playwright 11건(격리 `MOCK` 스택) 통과. 백엔드는 바뀐 것이 없어 **미실행**.

### M8 AI 연결 (2026-12-29, AT-102~110, ADR 0031, V0088)

- `./gradlew check --parallel --continue`: 399건 통과, 실패·건너뜀 0(실제 LS 서버 계약 테스트 제외). 모듈 의존 규칙(`mcp → common`) 포함.
- typecheck, Vitest 87건 통과. Playwright 12건(격리 `MOCK` 스택, 한 번에) 통과.
- 실제 Claude Code 2.1.358을 격리 스택에 연결: `claude mcp list`가 맞는 키는 연결됨, 틀린 키는 401로 표시. 그 뒤 전체 컨테이너 로그에 키 원문 0건.
- 키 표시 화면을 1280px·390px 캡처로 확인(응답은 가짜).
- **미실행:** AI와 실제로 대화하며 도구를 쓰는 것, 실제 LS 시세로 비중을 수량으로 바꾸는 것, 데이터가 있는 V0087 DB에서 V0088로 올리는 것, 취약점 검사(`scan.sh`).

### M8 AI의 가상 자산 관리와 실물 차단 (2026-12-29, AT-106·110·111~116, ADR 0032, V0089)

- `./gradlew check --parallel --continue`: 412건 통과, 실패·건너뜀 0(실제 LS 서버 계약 테스트 제외).
- typecheck, Vitest 87건 통과. Playwright 12건(격리 `MOCK` 스택, 한 번에) 통과. 그 뒤 `ai-connection.spec.ts`의 확인을 더 엄격하게 고쳐 그 테스트만 다시 돌려 통과.
- 실제 Claude Code를 격리 스택에 연결: 연결됨, 도구 26개. 그 뒤 전체 컨테이너 로그에 키 원문 0건, ERROR 0건.
- 시험 중 찾은 기존 오류: 수익률이 1,000% 이상이면 비중 자릿수 제한에 걸려 자산·포트폴리오 조회가 실패했다. 고치고 `PortfolioReturnsTest`에 넣었다.
- **미실행:** AI와 실제로 대화하며 도구를 쓰는 것, 실제 LS 시세, 데이터가 있는 사용자 DB(V0087)를 V0089로 올리는 것, 취약점 검사(`scan.sh`).
- 사용자 스택(2026-12-29): 백업 뒤 V0087 → V0089로 올림. 사용자·계좌·거래·포트폴리오·활성 배정 건수가 그대로이고, `mcp`를 포함한 앱이 정상, 키 없는 `/mcp`는 401, ERROR 로그 0건. 위의 "사용자 DB를 V0089로 올리는 것"은 이것으로 확인했다.

### 포트폴리오 삭제 (2026-12-29, AT-112·117·118, ADR 0033)

- `./gradlew check --parallel --continue`: 415건 통과, 실패·건너뜀 0. typecheck, Vitest 88건 통과(다른 검증과 동시에 돌렸을 때 1건이 실패했고, 단독으로 다시 돌려 모두 통과).
- Playwright(격리 `MOCK` 스택): 13건 중 12건 통과, `portfolio-delete.spec.ts`는 삭제 뒤 확인하는 테스트 선택자가 틀려 실패. 선택자와 모달 문구·간격을 고친 뒤 그 테스트만 다시 돌려 통과. ERROR 로그 0건.
- **미실행:** 사용자 데이터에서 삭제, 실제 S3에서 30일 뒤 파일 정리.
