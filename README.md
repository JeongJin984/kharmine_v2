# Kharmine

여러 계좌에 흩어진 보유 자산을 직접 기록하고, 목적별 포트폴리오의 목표 비중 대비 이탈을 시세로 보여 주는 웹 앱. 매매·주문 기능은 없다.

현재 **P0(M0~M6)** 이 되어 있다. 계좌·거래 입력 → 포트폴리오 배정 → 목표 비중과 투자 논리 발행 → 시세 갱신 → 이탈 확인의 한 사이클과 커뮤니티·라벨, 어드민, 탈퇴가 모의 시세로 동작한다.

**아직 서비스로 열 수 없다.** 시세는 모의 값이고, 출시 게이트(GATE-01~12)는 하나도 승인되지 않았으며, `APP_ENV=prod`로는 앱이 뜨지 않는다. 실제 시세(LS증권) 연동은 실제 키로 확인했지만 약관 확인 전이라 본인 확인용이다. 진행 상황과 남은 일은 [`docs/implementation-status.md`](docs/implementation-status.md).

## 빠른 시작

```bash
./scripts/dev-init.sh          # 1. 설정 파일(.env) 만들기
./scripts/run.sh up --build    # 2. 이미지를 만들고 전체를 띄우기
```

브라우저에서 http://localhost:8088 을 열고, `demo-a@example.com`과 `.env`의 `DEV_SEED_USER_PASSWORD` 값으로 로그인한다.

아래는 단계별 설명이다.

## 1. 준비

- **Docker**(Compose v2)가 켜져 있어야 한다.
- **bash 셸**(Windows는 Git Bash). `cmd`만 쓴다면 `scripts\run.bat`, `scripts\build.bat`으로 실행·빌드까지는 할 수 있다.
- 컨테이너 없이 직접 빌드·테스트하려면 **JDK 17 이상**(Java 21은 Gradle이 내려받는다)과 **Node 24**.
- 외부 키·계정은 필요 없다.

설정 파일은 한 번만 만든다.

```bash
./scripts/dev-init.sh
```

- `.env.example`을 복사해 `.env`를 만들고 DB·데모 사용자 비밀번호를 무작위로 채운다.
- `.env`가 이미 있으면 기존 값은 그대로 두고, 새로 생긴 항목만 끝에 덧붙인다. 업데이트를 받은 뒤 다시 실행해도 안전하다.
- `.env`는 커밋되지 않는다.

## 2. 빌드

띄울 때 `--build`를 주면 이미지가 함께 만들어지므로, 보통은 따로 빌드할 필요가 없다. 산출물만 필요할 때 쓴다.

| 명령 | 결과 |
|---|---|
| `./scripts/build.sh` | 실행 JAR 4개(`backend/{core,admin,worker,mcp}/build/libs/app.jar`)와 프런트 정적 파일(`frontend/dist`) |
| `./scripts/build.sh --images` | 컨테이너 이미지 5개(`kharmine-api`, `kharmine-admin`, `kharmine-worker`, `kharmine-mcp`, `kharmine-web`) |
| `./scripts/build.sh --clean` | 이전 산출물을 지우고 새로 빌드(`--images`와 함께 쓰면 Docker 캐시 없이) |

Windows `cmd`: `scripts\build.bat`(옵션 같음). 빌드는 테스트를 돌리지 않는다. 테스트는 [5. 검증](#5-검증)을 본다.

## 3. 실행

| 명령 | 동작 |
|---|---|
| `./scripts/run.sh up` | 전체를 띄우고 준비될 때까지 기다린 뒤 주소를 보여 준다 |
| `./scripts/run.sh up --build` | 이미지를 다시 만든 뒤 띄운다(코드를 바꿨을 때) |
| `./scripts/run.sh status` | 서비스 상태 |
| `./scripts/run.sh logs [서비스]` | 로그 따라 보기(Ctrl+C로 종료). 예: `logs api` |
| `./scripts/run.sh down` | 멈추고 컨테이너를 지운다. **데이터는 남는다** |

Windows `cmd`: `scripts\run.bat`(명령 같음. `.env`가 없으면 직접 만든다).

띄우는 순서는 `mysql` → `migrate`(스키마 적용) → `seed`(데이터 채우기) → `api`·`admin`·`worker`·`mcp` → `web`이고, `mailpit`·`objectstore`가 함께 뜬다.

| 주소 | 내용 |
|---|---|
| http://localhost:8088 | 사용자 웹 |
| http://localhost:8088/admin/login | Admin 로그인 |
| http://localhost:8025 | Mailpit: 로컬에서 보낸 메일(가입 확인·비밀번호 재설정)이 여기로 온다 |
| http://localhost:8080/actuator/health | api 상태 |
| http://localhost:8081/actuator/health | admin 상태 |

모든 포트는 `127.0.0.1`에만 열린다. 다른 프로그램과 겹치면 `.env`의 `*_HOST_PORT`를 바꾼다.

## 4. 데이터 채우기

띄울 때마다 `seed` 단계가 자동으로 돈다. 이미 있는 데이터는 건드리지 않으므로 여러 번 띄워도 결과가 같다. 로컬(`APP_ENV=local`)에서만 동작한다.

### 자동으로 들어가는 것

| 데이터 | 내용 |
|---|---|
| 권한·역할·그룹 | 기본 권한 27개, 역할 4개(USER·BATCH_OPERATOR·MODERATOR·ADMIN), 그룹 2개. 스키마와 함께 들어간다 |
| 데모 사용자 2명 | `demo-a@example.com`(닉네임 데모A), `demo-b@example.com`(데모B). 일반 회원이고 이메일 확인이 끝난 상태다 |
| 종목 목록 | 모의 시세(`MOCK`)면 worker가 테스트용 가상 종목 4개를, 실제 시세(`LS_SEC`)면 실제 종목 목록을 받는다 |
| 리포트 저장소 버킷 | 로컬 S3 호환 서버(SeaweedFS)에 `REPORT_STORAGE_BUCKET` 버킷을 만들고 버전 관리를 켠다 |

데모 사용자의 비밀번호는 `.env`의 `DEV_SEED_USER_PASSWORD`다(`dev-init.sh`가 무작위로 만든 값). 이 값을 비우면 데모 사용자를 만들지 않는다.

계좌·거래·포트폴리오·글은 만들지 않는다. 로그인해서 직접 입력한다.

### 포트폴리오·리포트 써 보기

1. 계좌에 보유·거래를 입력한다(상단 `계좌`).
2. `포트폴리오`에서 새 포트폴리오를 만들고 `배정`에서 자산을 고른다. 배정 대상은 슬롯(계좌 + 종목 또는 통화)의 전체 수량이다.
3. `투자 논리·계획`에서 제목·본문(Markdown)·목표 비중을 쓰고 발행한다. 목표 합계가 정확히 100%여야 발행된다. 발행본은 고칠 수 없고, 고치려면 새 버전을 발행한다.
4. `개요`에서 현재·목표·이탈(%p)·허용 범위를 본다. 값은 서버가 계산한 것이고 매매 기능은 없다.
5. `리포트`에서 추가 리포트를 태그와 함께 쓸 수 있다. 상단 `리포트`는 내 모든 포트폴리오의 추가 리포트다.

### 커뮤니티·라벨 써 보기

- 상단 `커뮤니티`에서 글을 읽고 쓴다(로그인 회원만). 글쓴이는 닉네임으로만 보이고 이메일·계좌·금액은 나오지 않는다.
- 보유 라벨은 **기본 꺼짐**이다. `설정`에서 켜면 종목 게시판의 내 글·댓글에 그 종목의 라벨이 붙는다: `보유 중(본인 입력)`, 그 종목이 내 전체 자산의 20% 이상이면 `고비중(본인 입력 기준)`. 내가 입력한 기록으로 계산한 것이고 서비스가 보유를 확인한 것이 아니다. 모의 시세로 계산한 고비중에는 `데모`가 붙는다.
- 거래를 입력하거나 계좌를 보관하면 라벨은 worker가 다시 계산할 때까지 잠깐 보이지 않는다. 설정에서 끄면 바로 사라진다.
- 글 상세에서 신고와 작성자 차단을 할 수 있고, 차단 목록은 `설정`에 있다.

리포트는 본인만 본다. 발행한 본문은 객체 저장소(로컬은 SeaweedFS)에 파일로 저장되고, 저장소가 꺼져 있으면 발행·열람만 실패하고(503) 나머지는 동작한다.

### 실제 시세로 바꾸기 (LS증권, 본인 확인용)

1. LS증권 OPEN API에서 받은 키를 `.env`에 넣는다. 이 파일은 커밋되지 않는다. 키를 채팅·이슈·화면에 붙이지 않는다.
   ```
   LS_SEC_APP_KEY=...
   LS_SEC_APP_SECRET=...
   ```
2. `./scripts/live-contract.sh`로 실제 서버와 맞는지 확인한다(시세·종목 목록·환율 조회만 한다).
3. `.env`의 `MARKET_DATA_PROVIDER=LS_SEC`로 바꾸고 `./scripts/run.sh up --build`. 종목 목록을 받은 뒤 검색할 수 있다.

키는 worker에만 파일로 전달된다. 모의 시세용 가상 종목은 검색되지 않는다. 모의 시세로 돌아가려면 `MARKET_DATA_PROVIDER=MOCK`. **약관 확인(GATE-02·05) 전에는 다른 사람에게 보여 주지 않는다.** localhost가 아닌 주소로는 뜨지 않는다.

### 계좌 불러오기 (LS증권)

`계좌`나 `포트폴리오` 화면의 **계좌 불러오기**에서 LS증권 앱키·시크릿키를 넣으면 잔고를 한 번 읽어 "예상 포트폴리오 구성"으로 보여 준다. 여기서 값을 고치고 `저장`을 누르면 계좌 하나와 그 계좌 전체가 담긴 포트폴리오 하나가 생기고, 닫으면 아무것도 남지 않는다.

- **키는 저장하지 않는다.** `.env`에도 적지 않는다(`.env`의 `LS_SEC_*`는 시세용 운영자 키다).
- 실제 종목으로 맞추므로 `MARKET_DATA_PROVIDER=LS_SEC`일 때 쓸 수 있다. `MOCK`이면 실제 종목이 모두 "지원하지 않는 종목"으로 나온다.
- localhost에서만 켤 수 있다. 끄려면 `.env`에 `ACCOUNT_IMPORT_ENABLED=false`.

### AI 연결 (MCP)

쓰고 있는 AI 앱에 말로 설명하면 AI가 **가상** 계좌·거래·자산·포트폴리오와 계획·리포트의 **초안**을 보고, 만들고, 고치고, 지운다. 실물 계좌와 실물 자산이 담긴 적이 있는 포트폴리오는 AI에게 없는 것처럼 보인다. 발행과 공개는 화면에서 직접 한다.

1. **설정 › AI 연결**에서 이름과 비밀번호를 넣고 키를 만든다. 키는 그때 한 번만 보인다.
2. 화면에 나온 명령을 터미널에 붙여 넣는다: `claude mcp add --transport http kharmine http://localhost:8088/mcp --header "Authorization: Bearer <키>"`. 다른 AI 앱은 MCP 서버(HTTP) 추가에 주소와 헤더를 넣는다.
3. AI에게 말한다. 예: "1,000만 원으로 배당주 60, 채권 ETF 30, 현금 10인 가상 포트폴리오를 만들고 이유를 초안으로 써 줘."

- 이 컴퓨터에서 도는 AI 앱만 연결된다. AI에게 한 말, 가상 자산의 수량·금액·수익률, 초안은 그 AI 회사로 간다. 실물 자산은 보내지 않는다.
- 키는 5개까지, 90일 뒤 만료된다. 같은 화면에서 지우면 바로 끊긴다.

### 시세(모의)

- 가격은 **모의 시세**다. 화면 위에 `데모 시세 — 실제 가격이 아닙니다`가 항상 보인다. 값은 고정이다: X 50,000 · Y 50,000 · Z 100,000 KRW, KHUS 100 USD, 환율 1 USD = 1,400 KRW.
- 화면을 열 때와 "시세 갱신" 버튼으로 갱신을 요청하면 `worker`가 받아 온다. 60초 안에 받은 종목은 다시 받지 않고, 버튼은 30초에 한 번만 누를 수 있다.
- 매일 23:59(한국 시간)에 전체 갱신, 07:30에 종목 목록 갱신, 04:00에 리포트 파일 정리가 자동으로 등록된다. 끄려면 `.env`에 `BATCH_SCHEDULER_ENABLED=false`를 둔다.

### 관리자 계정 만들기

관리자는 자동으로 만들어지지 않는다. 둘 중 하나를 쓴다.

**방법 A. `.env`에 적어 두기** — 띄울 때마다 없으면 만들어진다.

```
BOOTSTRAP_ADMIN_EMAIL=you@example.com
BOOTSTRAP_ADMIN_NICKNAME=운영자
BOOTSTRAP_ADMIN_PASSWORD=12자 이상의 비밀번호
```

적은 뒤 `./scripts/run.sh up`을 실행한다.

- 셋 다 비우면 만들지 않는다. **일부만 채우면 `seed`가 실패해 스택이 뜨지 않는다.**
- 닉네임은 2~20자이고 다른 사용자와 겹치면 안 된다. 비밀번호는 12~128자다.
- 계정이 이미 있으면 관리자 그룹에 넣기만 한다. **`.env`의 비밀번호를 나중에 바꿔도 기존 계정의 비밀번호는 바뀌지 않는다.**
- 비밀번호가 `.env`에 평문으로 남는다. 다른 곳에서 쓰는 비밀번호를 적지 않는다.

**2단계 인증(선택):** `.env`에서 `ADMIN_MFA_REQUIRED=true`로 바꾸고 `./scripts/run.sh up`을 하면, 어드민 로그인 뒤 인증 앱(Google Authenticator 등) 등록 화면이 나온다. 로컬 기본은 `false`, 운영은 필수다. 이 버전으로 올린 뒤 처음 한 번은 `docker compose` 대신 `run.sh`(또는 `run.bat`)로 띄운다. 암호화 키를 `.env`에 추가해 준다.

**방법 B. 대화형 스크립트** — 비밀번호를 파일에 남기지 않는다. 스택이 떠 있는 상태에서 터미널로 실행한다.

```bash
./scripts/bootstrap-dev-user.sh
```

이메일·닉네임·비밀번호를 물어본다. 이미 있는 계정의 이메일을 넣으면 그 계정을 관리자로 올린다.

만든 뒤 http://localhost:8088/admin/login 에서 로그인한다. 좌측 메뉴는 보유 권한에 맞는 것만 보인다.

| 메뉴 | 화면 | 권한 |
|---|---|---|
| 운영 › 현황 | 권한별 카드(시세 키 인증 실패·지연·매핑 실패·실패 작업·신고·온라인) | admin:access |
| 시세 › 시세 현황 | 제공자·오늘 건수·대기열·오류 코드·누락 회차, 지연·누락 종목, 매핑 실패와 수동 연결 | batch:read (연결은 batch:configure) |
| 배치 › 작업·수동 실행·스케줄 | 실행 기록(요청→대상→실행), 수동 실행·검증 전용, 재시작·중지·취소, 스케줄·시세 설정 | batch:read / batch:run / batch:configure |
| 커뮤니티 › 신고 | 신고 처리·기각, 글·댓글 숨김·복구, 작성자 커뮤니티 제한 | community:moderate |
| 사용자 › 사용자·세션 | 마스킹 목록, 정지·해제, 세션 종료 | user:read / user:suspend / session:* |
| 권한 › 그룹·역할 | 그룹·역할·멤버·권한 관리 | iam:manage |
| 감사 › 감사 로그 | 운영 행위 기록 | audit:read |

정지·IAM 변경·수동 실행·스케줄 변경·매핑 처리는 최근 5분 안의 비밀번호 재확인이 필요하다. 모든 변경은 사유가 필수이고 감사 로그에 남는다. 운영 절차는 `docs/operations-runbook.md`.

### 직접 가입해 보기

1. http://localhost:8088/signup 에서 가입한다(아무 이메일 주소나 쓸 수 있다. 실제로 발송되지 않는다).
2. http://localhost:8025 (Mailpit)에서 확인 메일을 열어 링크를 누른다.
3. 로그인한다.
4. **계좌**에서 계좌를 만들고, 계좌를 열어 거래를 입력한다. 종목은 `KHX`, `KHY`, `KHZ`, `KHUS`만 검색된다.
5. "시세 갱신"을 누르면 평가금액이 나타난다.

### 데이터를 모두 지우고 새로 시작하기

```bash
./scripts/reset-dev-data.sh    # 확인을 위해 kharmine 을 입력해야 한다
./scripts/run.sh up
```

로컬 DB와 객체 저장소의 데이터가 전부 지워지고, 다시 띄우면 위의 자동 데이터가 새로 들어간다. `.env`는 그대로다.

## 5. 검증

```bash
./scripts/verify.sh             # 프런트 타입·테스트·빌드, 백엔드 단위·MySQL 통합 테스트, 비밀값·의존성 검사
./scripts/verify.sh --compose   # 위에 더해, 떠 있는 스택의 서비스 상태 확인과 브라우저 E2E(Playwright)
```

- 백엔드 통합 테스트는 Testcontainers로 `mysql:9.7.4`와 S3 호환 서버(`chrislusf/seaweedfs:4.59`)를 띄우므로 Docker가 켜져 있어야 한다.
- `--compose`는 스택이 떠 있어야 한다(`./scripts/run.sh up`).

개별 실행:

```bash
cd backend && ./gradlew check
cd frontend && npm ci && npm run typecheck && npm test && npm run build
cd frontend && npm run e2e      # 스택이 떠 있어야 한다
./scripts/scan.sh               # 비밀값(gitleaks)과 의존성 취약점(osv-scanner). 첫 실행은 취약점 DB를 받느라 몇 분 걸린다
```

- **API 계약:** `docs/openapi.yaml`은 코드에서 만든다. core 테스트가 코드 = 스펙 표 = yaml인지, 실제 응답이 yaml과 맞는지 검사한다. API를 바꿨으면 다시 만든다.

  ```bash
  cd backend && OPENAPI_WRITE=1 ./gradlew :core:test --tests '*OpenApiContractIT'
  ```

- **성능 측정:** `scripts/perf/run.sh`(대표 데이터 거래 100만 건, 동시 20명). 데이터를 대량으로 넣으므로 개발 스택과 이름이 다른 격리 스택에서만 돈다. 사용법은 파일 첫머리, 결과는 `docs/test-results.md`와 `docs/query-plans.md`.

## 6. 막혔을 때

| 증상 | 확인할 것 |
|---|---|
| `up`이 `seed` 오류로 멈춤 | `docker compose --profile dev logs seed`. 대개 `BOOTSTRAP_ADMIN_*`를 일부만 채웠거나, 비밀번호가 12자 미만이거나, 닉네임이 겹친 경우다 |
| 웹에서 502가 잠깐 보임 | api·admin을 다시 띄운 직후 몇 초 동안 그럴 수 있다. 잠시 뒤 새로 고친다 |
| 평가금액이 "계산 불가" | 아직 시세를 받지 않은 종목이 있다. "시세 갱신"을 누르거나 `./scripts/run.sh logs worker`를 본다 |
| `up`이 `migrate` 오류로 멈춤 | `docker compose --profile dev logs migrate`. 예전에 만든 DB 볼륨이면 `./scripts/reset-dev-data.sh`로 새로 만든다 |
| 포트가 이미 사용 중 | `.env`의 `*_HOST_PORT`를 바꾼다 |
| 데모 사용자로 로그인이 안 됨 | `.env`의 `DEV_SEED_USER_PASSWORD` 값을 그대로 썼는지 확인한다. 계정이 만들어진 뒤에 이 값을 바꿨다면 기존 계정에는 반영되지 않는다 |
| 가입 메일이 안 옴 | 실제 메일함이 아니라 http://localhost:8025 로 온다 |
| 로그인 시도가 막힘(429) | 실패 10회에 15분 제한이 걸린다. 기다리거나 `./scripts/run.sh down` 후 다시 띄운다. "지금 요청이 많습니다"는 동시 로그인이 몰린 것이니 몇 초 뒤 다시 한다 |
| 앱이 `Startup blocked by the readiness guard`로 멈춤 | `.env`의 `APP_ENV`가 `local`인지 확인한다. 비어 있거나 `prod`면 준비되지 않은 항목을 나열하고 뜨지 않는다 |

## 구조

```text
backend/    Gradle 모듈 5개: common(라이브러리) · core(api) · admin · worker · mcp(AI 연결)
frontend/   React 19 + TypeScript + Vite, e2e/는 Playwright
docker/     로컬 컨테이너 초기화 스크립트
scripts/    dev-init, run, build, verify, scan, bootstrap-dev-user, reset-dev-data, aws/, perf/
spec/ ui/   기준 문서와 와이어프레임
docs/       진행표, ADR, 의존성 근거, 아키텍처 요약, 테스트 결과, OpenAPI, 쿼리 계획, 위협 모델, Runbook
```

기준 문서와 작업 규칙은 [`CLAUDE.md`](CLAUDE.md)를 본다.
