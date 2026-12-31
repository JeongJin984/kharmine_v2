# Kharmine

여러 계좌에 흩어진 보유 자산을 직접 기록하고, 목적별 포트폴리오의 목표 비중 대비 이탈을 시세로 보여 주는 웹 앱. 매매·주문 기능은 없다.

현재 **P0(M0~M6)** 이 되어 있다. 계좌·거래 입력 → 포트폴리오 배정 → 목표 비중과 투자 논리 발행 → 시세 갱신 → 이탈 확인의 한 사이클과 커뮤니티·라벨, 어드민, 탈퇴가 모의 시세로 동작한다.

**아직 서비스로 열 수 없다.** 시세는 모의 값이고, 출시 게이트(GATE-01~12)는 하나도 승인되지 않았으며, `APP_ENV=prod`로는 앱이 뜨지 않는다. 실제 시세(LS증권) 연동은 실제 키로 확인했지만 약관 확인 전이라 본인 확인용이다. 진행 상황과 남은 일은 [`docs/implementation-status.md`](docs/implementation-status.md).

## 빠른 시작

```bash
./scripts/dev/dev-init.sh          # 1. 설정 파일(.env) 만들기
./scripts/dev/run.sh up --build    # 2. 이미지를 만들고 전체를 띄우기
```

브라우저에서 http://localhost:8088 을 열고, `demo-a@example.com`과 `.env`의 `DEV_SEED_USER_PASSWORD` 값으로 로그인한다.

아래 1~6장은 개발(로컬) 사용법이고, 7장은 배포(스테이징·운영)다.

## 스크립트 한눈에

개발용은 `scripts/dev/`, 운영용은 `scripts/ops/`에 있다. 모두 저장소 어느 폴더에서 실행해도 된다. `--help`가 있는 것은 표에 적었다.

**개발 (`scripts/dev/`)** — 이 컴퓨터의 로컬 스택(`compose.yaml`, `.env`)을 다룬다.

| 스크립트 | 하는 일 | 자세히 |
|---|---|---|
| `dev-init.sh` | `.env`를 만들고 비밀값을 무작위로 채운다. 있는 값은 바꾸지 않는다 | [1. 준비](#1-준비) |
| `run.sh` · `run.bat` | 로컬 스택을 띄우고(`up`), 멈추고(`down`), 상태(`status`)·로그(`logs`)를 본다. `--help` | [3. 실행](#3-실행) |
| `build.sh` · `build.bat` | 실행 JAR·정적 파일, 또는 `--images`로 컨테이너 이미지를 만든다. `--help` | [2. 빌드](#2-빌드) |
| `verify.sh` | 타입 검사·테스트·빌드·취약점 검사. `--compose`면 떠 있는 스택 확인과 브라우저 E2E까지 | [5. 검증](#5-검증) |
| `scan.sh` | 비밀값(gitleaks)과 의존성 취약점(osv-scanner) 검사 | [5. 검증](#5-검증) |
| `bootstrap-dev-user.sh` | 로컬 관리자(운영자 계정)를 대화형으로 만든다 | [관리자 계정 만들기](#관리자-계정-만들기) |
| `reset-dev-data.sh` | 로컬 DB·객체 저장소 데이터를 전부 지운다 | [데이터를 모두 지우고 새로 시작하기](#데이터를-모두-지우고-새로-시작하기) |
| `live-contract.sh` | 실제 시세 제공자(LS증권)와의 계약 테스트. `.env`의 키를 쓴다 | [실제 시세로 바꾸기](#실제-시세로-바꾸기-ls증권-본인-확인용) |
| `backup/verify-restore.sh` | 로컬 DB를 백업해 임시 MySQL에 되살리고 원본과 비교한다 | [5. 검증](#5-검증) |
| `perf/run.sh` | 성능 측정(격리 스택 전용): `seed`, `explain`, `load` | [5. 검증](#5-검증) |

**운영 (`scripts/ops/`)** — 배포 대상 서버를 다룬다. 로컬 스택은 건드리지 않는다.

| 스크립트 | 하는 일 | 자세히 |
|---|---|---|
| `deploy.sh` · `deploy.bat` | 검증 → 이미지 빌드 → 배포. `verify`·`build`·`release`·`status`·`logs`·`down`. `--help` | [7. 배포 (스테이징·운영)](#7-배포-스테이징운영) |
| `aws/create-report-bucket.sh` | 리포트 본문용 S3 버킷을 만들고 규칙대로 설정한다 | [스테이징에 올리기](#스테이징에-올리기) |

## 1. 준비

- **Docker**(Compose v2)가 켜져 있어야 한다.
- **bash 셸**(Windows는 Git Bash). `cmd`만 쓴다면 `scripts\dev\run.bat`, `scripts\dev\build.bat`, `scripts\ops\deploy.bat`으로 실행·빌드·배포까지는 할 수 있다(검증·초기화 스크립트는 bash가 필요하다).
- 컨테이너 없이 직접 빌드·테스트하려면 **JDK 17 이상**(Java 21은 Gradle이 내려받는다)과 **Node 24**.
- 외부 키·계정은 필요 없다.

설정 파일은 한 번만 만든다.

```bash
./scripts/dev/dev-init.sh
```

- `.env.example`을 복사해 `.env`를 만들고 DB·데모 사용자 비밀번호를 무작위로 채운다.
- `.env`가 이미 있으면 기존 값은 그대로 두고, 새로 생긴 항목만 끝에 덧붙인다. 업데이트를 받은 뒤 다시 실행해도 안전하다.
- `.env`는 커밋되지 않는다.

## 2. 빌드

띄울 때 `--build`를 주면 이미지가 함께 만들어지므로, 보통은 따로 빌드할 필요가 없다. 산출물만 필요할 때 쓴다.

| 명령 | 결과 |
|---|---|
| `./scripts/dev/build.sh` | 실행 JAR 4개(`backend/{core,admin,worker,mcp}/build/libs/app.jar`)와 프런트 정적 파일(`frontend/dist`) |
| `./scripts/dev/build.sh --images` | 컨테이너 이미지 5개(`kharmine-api`, `kharmine-admin`, `kharmine-worker`, `kharmine-mcp`, `kharmine-web`) |
| `./scripts/dev/build.sh --clean` | 이전 산출물을 지우고 새로 빌드(`--images`와 함께 쓰면 Docker 캐시 없이) |

Windows `cmd`: `scripts\dev\build.bat`(옵션 같음). 빌드는 테스트를 돌리지 않는다. 테스트는 [5. 검증](#5-검증)을 본다.

## 3. 실행

| 명령 | 동작 |
|---|---|
| `./scripts/dev/run.sh up` | 전체를 띄우고 준비될 때까지 기다린 뒤 주소를 보여 준다 |
| `./scripts/dev/run.sh up --build` | 이미지를 다시 만든 뒤 띄운다(코드를 바꿨을 때) |
| `./scripts/dev/run.sh status` | 서비스 상태 |
| `./scripts/dev/run.sh logs [서비스]` | 로그 따라 보기(Ctrl+C로 종료). 예: `logs api` |
| `./scripts/dev/run.sh down` | 멈추고 컨테이너를 지운다. **데이터는 남는다** |

Windows `cmd`: `scripts\dev\run.bat`(명령 같음. `.env`가 없으면 직접 만든다).

띄우는 순서는 `mysql` → `migrate`(스키마 적용) → `seed`(데이터 채우기) → `api`·`admin`·`worker`·`mcp` → `web`이고, `objectstore`가 함께 뜬다.

| 주소 | 내용 |
|---|---|
| http://localhost:8088 | 사용자 웹 |
| http://localhost:8088/admin/login | Admin 로그인 |
| http://localhost:8080/actuator/health | api 상태 |
| http://localhost:8081/actuator/health | admin 상태 |

모든 포트는 `127.0.0.1`에만 열린다. 다른 프로그램과 겹치면 `.env`의 `*_HOST_PORT`를 바꾼다.

## 4. 데이터 채우기

띄울 때마다 `seed` 단계가 자동으로 돈다. 이미 있는 데이터는 건드리지 않으므로 여러 번 띄워도 결과가 같다. 로컬(`APP_ENV=local`)에서만 동작한다.

### 자동으로 들어가는 것

| 데이터 | 내용 |
|---|---|
| 권한·역할·그룹 | 기본 권한 27개, 역할 4개(USER·BATCH_OPERATOR·MODERATOR·ADMIN), 그룹 2개. 스키마와 함께 들어간다 |
| 데모 사용자 2명 | `demo-a@example.com`(닉네임 데모A), `demo-b@example.com`(데모B). 일반 회원이고 바로 로그인할 수 있다 |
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
2. `./scripts/dev/live-contract.sh`로 실제 서버와 맞는지 확인한다(시세·종목 목록·환율 조회만 한다).
3. `.env`의 `MARKET_DATA_PROVIDER=LS_SEC`로 바꾸고 `./scripts/dev/run.sh up --build`. 종목 목록을 받은 뒤 검색할 수 있다.

키는 worker에만 파일로 전달된다. 모의 시세용 가상 종목은 검색되지 않는다. 모의 시세로 돌아가려면 `MARKET_DATA_PROVIDER=MOCK`. **약관 확인(GATE-02·05) 전에는 다른 사람에게 보여 주지 않는다.** localhost가 아닌 주소로는 뜨지 않는다.

### 계좌 불러오기 (LS증권)

`계좌`나 `포트폴리오` 화면의 **계좌 불러오기**에서 LS증권 앱키·시크릿키를 넣으면 잔고를 한 번 읽어 "예상 포트폴리오 구성"으로 보여 준다. 여기서 값을 고치고 `저장`을 누르면 계좌 하나와 그 계좌 전체가 담긴 포트폴리오 하나가 생기고, 닫으면 아무것도 남지 않는다.

- **키는 저장하지 않는다.** `.env`에도 적지 않는다(`.env`의 `LS_SEC_*`는 시세용 운영자 키다).
- 실제 종목으로 맞추므로 `MARKET_DATA_PROVIDER=LS_SEC`일 때 쓸 수 있다. `MOCK`이면 실제 종목이 모두 "지원하지 않는 종목"으로 나온다.
- localhost에서만 켤 수 있다. 끄려면 `.env`에 `ACCOUNT_IMPORT_ENABLED=false`.
- 꺼져 있는 환경(스테이징·운영 포함)에서는 **버튼이 보이지 않는다.** 눌러서 증권사 키를 넣은 뒤에야 거부되면 쓰지도 않을 키가 이미 서버로 간 뒤이기 때문이다.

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
- 매일 23:59(한국 시간)에 전체 갱신, 07:30에 종목 목록 갱신, 08:00과 16:10에 일별 종가 갱신(포트폴리오 수익률 그래프용. 08:00은 미국 장, 16:10은 국내 장이 끝난 뒤다. 새로 담은 종목의 그래프를 바로 보려면 관리자 페이지 작업 메뉴에서 DAILY_CLOSE_SYNC를 직접 실행), 04:00에 리포트 파일 정리가 자동으로 등록된다. 끄려면 `.env`에 `BATCH_SCHEDULER_ENABLED=false`를 둔다.

### 관리자 계정 만들기

관리자 페이지에 로그인하는 **운영자 계정**은 서비스에 로그인하는 **회원 계정**과 완전히 따로다(ADR 0039). 운영자 계정으로는 서비스에, 회원 계정으로는 관리자 페이지에 로그인할 수 없다. 같은 이메일을 양쪽에 써도 서로 다른 계정이고 비밀번호도 따로다. 여기서 만드는 것은 운영자 계정이고, 서비스에서 쓸 회원 계정은 아래 "사용자 계정 만들기"로 만든다.

운영자는 자동으로 만들어지지 않는다. 둘 중 하나를 쓴다.

**방법 A. `.env`에 적어 두기** — 띄울 때마다 없으면 만들어진다.

```
BOOTSTRAP_ADMIN_EMAIL=you@example.com
BOOTSTRAP_ADMIN_NICKNAME=운영자
BOOTSTRAP_ADMIN_PASSWORD=12자 이상의 비밀번호
```

적은 뒤 `./scripts/dev/run.sh up`을 실행한다.

- 셋 다 비우면 만들지 않는다. **일부만 채우면 `seed`가 실패해 스택이 뜨지 않는다.**
- `BOOTSTRAP_ADMIN_NICKNAME`은 운영자 이름(1~60자)으로 쓴다. 비밀번호는 12~128자다.
- 같은 이메일의 운영자가 이미 있으면 관리자 그룹에 넣기만 한다. **`.env`의 비밀번호를 나중에 바꿔도 기존 운영자의 비밀번호는 바뀌지 않는다.**
- **이전 버전에서 올렸다면:** 예전에 관리자였던 계정은 회원 계정으로만 남는다. `.env`의 `BOOTSTRAP_ADMIN_*`가 그대로면 다음 `run.sh up`에서 같은 이메일·비밀번호의 운영자 계정이 새로 만들어진다. 서비스에는 예전 계정(회원)으로 그대로 로그인한다.
- 비밀번호가 `.env`에 평문으로 남는다. 다른 곳에서 쓰는 비밀번호를 적지 않는다.

**2단계 인증(선택):** `.env`에서 `ADMIN_MFA_REQUIRED=true`로 바꾸고 `./scripts/dev/run.sh up`을 하면, 어드민 로그인 뒤 인증 앱(Google Authenticator 등) 등록 화면이 나온다. 로컬 기본은 `false`, 운영은 필수다. 이 버전으로 올린 뒤 처음 한 번은 `docker compose` 대신 `run.sh`(또는 `run.bat`)로 띄운다. 암호화 키를 `.env`에 추가해 준다.

**방법 B. 대화형 스크립트** — 비밀번호를 파일에 남기지 않는다. 스택이 떠 있는 상태에서 터미널로 실행한다.

```bash
./scripts/dev/bootstrap-dev-user.sh
```

이메일·이름·비밀번호를 물어본다. 이미 있는 운영자의 이메일을 넣으면 그 운영자를 관리자 그룹에 넣는다(비밀번호는 바꾸지 않는다). 회원 계정을 관리자로 올리지는 않는다.

만든 뒤 http://localhost:8088/admin/login 에서 로그인한다. 상단 메뉴는 보유 권한에 맞는 것만 보인다(그룹 이름을 누르면 펼쳐진다). 운영자를 더 만들려면 **권한 › 운영자 › 운영자 계정 만들기**에서 만들고 **권한 › 그룹**에서 그룹에 넣는다. 만든 직후의 운영자는 권한이 없다.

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

### 사용자 계정 만들기

가입 화면은 없다. 계정은 관리자가 어드민에서 만들고, 사용자는 일회용 링크로 자기 비밀번호를 정한다(ADR 0036). 서비스는 메일을 보내지 않는다.

1. 운영자 계정으로 http://localhost:8088/admin/login 에 로그인한다(위 "관리자 계정 만들기").
2. **사용자 › 사용자 › 계정 만들기**에서 이메일·닉네임·사유를 넣고 만든다. `iam:manage` 권한과 비밀번호 재확인이 필요하다.
3. 다음 화면에 **비밀번호 설정 링크**가 한 번 나온다. 이 링크를 사용자에게 직접 전달한다. 화면을 벗어나면 다시 볼 수 없다.
4. 사용자가 링크를 열어 비밀번호를 정하면 로그인할 수 있다. 관리자는 비밀번호를 알 수 없다. 서비스(http://localhost:8088)에만 로그인되는 회원 계정이다.
5. **계좌**에서 계좌를 만들고, 계좌를 열어 거래를 입력한다. 모의 시세에서는 종목이 `KHX`, `KHY`, `KHZ`, `KHUS`만 검색된다. "시세 갱신"을 누르면 평가금액이 나타난다.

- 링크는 24시간 동안 한 번만 쓸 수 있다. 링크를 가진 사람은 누구나 그 계정의 비밀번호를 정할 수 있으니 본인에게만 전달한다.
- **비밀번호를 잊었을 때**도 같다. 관리자가 사용자 상세 화면의 **비밀번호 설정 링크 발급**에서 새 링크를 낸다. 앞서 낸 링크는 못 쓰게 되고, 사용자가 새 비밀번호를 정하면 그 계정의 세션과 AI 연결 키가 모두 끊긴다.
- 이메일은 로그인 ID로만 쓴다. 주소가 맞는지 확인하지 않는다.
- 로그인한 사용자는 **설정**에서 비밀번호를 직접 바꿀 수 있다.

### 데이터를 모두 지우고 새로 시작하기

```bash
./scripts/dev/reset-dev-data.sh    # 확인을 위해 kharmine 을 입력해야 한다
./scripts/dev/run.sh up
```

로컬 DB와 객체 저장소의 데이터가 전부 지워지고, 다시 띄우면 위의 자동 데이터가 새로 들어간다. `.env`는 그대로다.

## 5. 검증

```bash
./scripts/dev/verify.sh             # 프런트 타입·테스트·빌드, 백엔드 단위·MySQL 통합 테스트, 비밀값·의존성 검사
./scripts/dev/verify.sh --compose   # 위에 더해, 떠 있는 스택의 서비스 상태 확인과 브라우저 E2E(Playwright)
```

- 백엔드 통합 테스트는 Testcontainers로 `mysql:9.7.4`와 S3 호환 서버(`chrislusf/seaweedfs:4.59`)를 띄우므로 Docker가 켜져 있어야 한다.
- `--compose`는 스택이 떠 있어야 한다(`./scripts/dev/run.sh up`).

개별 실행:

```bash
cd backend && ./gradlew check
cd frontend && npm ci && npm run typecheck && npm test && npm run build
cd frontend && npm run e2e      # 스택이 떠 있어야 한다
./scripts/dev/scan.sh               # 비밀값(gitleaks)과 의존성 취약점(osv-scanner). 첫 실행은 취약점 DB를 받느라 몇 분 걸린다
```

- **API 계약:** `docs/openapi.yaml`은 코드에서 만든다. core 테스트가 코드 = 스펙 표 = yaml인지, 실제 응답이 yaml과 맞는지 검사한다. API를 바꿨으면 다시 만든다.

  ```bash
  cd backend && OPENAPI_WRITE=1 ./gradlew :core:test --tests '*OpenApiContractIT'
  ```

- **백업 복구 검증:** 떠 있는 로컬 스택의 DB를 백업해 임시 MySQL에 되살리고 원본과 비교한다. 원본은 읽기만 하고, 백업 파일과 임시 컨테이너는 끝나면 지운다.

  ```bash
  ./scripts/dev/backup/verify-restore.sh
  ```

- **성능 측정:** 대표 데이터(거래 100만 건, 동시 20명)로 잰다. 데이터를 대량으로 넣으므로 개발 스택과 이름이 다른 격리 스택에서만 돈다(이름이 `kharmine`이면 거부한다). 결과는 `docs/test-results.md`와 `docs/query-plans.md`.

  ```bash
  COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/run.sh up --build       # 격리 스택 띄우기(포트는 .env에서 바꾼다)
  COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/perf/run.sh seed        # 데이터 생성(한 번)
  COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/perf/run.sh explain     # 실행 계획
  COMPOSE_PROJECT_NAME=kharmine-perf ./scripts/dev/perf/run.sh load 45     # 부하(초)
  ```

## 6. 막혔을 때

| 증상 | 확인할 것 |
|---|---|
| `up`이 `seed` 오류로 멈춤 | `docker compose --profile dev logs seed`. 대개 `BOOTSTRAP_ADMIN_*`를 일부만 채웠거나, 비밀번호가 12자 미만이거나, 닉네임이 겹친 경우다 |
| 웹에서 502가 잠깐 보임 | api·admin을 다시 띄운 직후 몇 초 동안 그럴 수 있다. 잠시 뒤 새로 고친다 |
| 평가금액이 "계산 불가" | 아직 시세를 받지 않은 종목이 있다. "시세 갱신"을 누르거나 `./scripts/dev/run.sh logs worker`를 본다 |
| `up`이 `migrate` 오류로 멈춤 | `docker compose --profile dev logs migrate`. 예전에 만든 DB 볼륨이면 `./scripts/dev/reset-dev-data.sh`로 새로 만든다 |
| 포트가 이미 사용 중 | `.env`의 `*_HOST_PORT`를 바꾼다 |
| 데모 사용자로 로그인이 안 됨 | `.env`의 `DEV_SEED_USER_PASSWORD` 값을 그대로 썼는지 확인한다. 계정이 만들어진 뒤에 이 값을 바꿨다면 기존 계정에는 반영되지 않는다 |
| 로그인 화면에 가입이 없음 | 가입 화면은 없다. 관리자가 어드민에서 계정을 만든다("사용자 계정 만들기") |
| 비밀번호 설정 링크가 "만료되었거나 이미 사용되었습니다" | 24시간이 지났거나 이미 썼거나 관리자가 새 링크를 낸 것이다. 관리자에게 새 링크를 받는다 |
| 로그인 시도가 막힘(429) | 실패 10회에 15분 제한이 걸린다. 기다리거나 `./scripts/dev/run.sh down` 후 다시 띄운다. "지금 요청이 많습니다"는 동시 로그인이 몰린 것이니 몇 초 뒤 다시 한다 |
| 앱이 `Startup blocked by the readiness guard`로 멈춤 | `.env`의 `APP_ENV`가 `local`인지 확인한다. 비어 있거나 `prod`면 준비되지 않은 항목을 나열하고 뜨지 않는다 |

## 7. 배포 (스테이징·운영)

검증 → 이미지 빌드 → 배포를 `scripts/ops/deploy.sh`(Windows `cmd`는 `scripts\ops\deploy.bat`, 명령·옵션 같음) 하나로 돌린다. 단계는 `docker/compose/`의 compose 파일로 나뉘어 있다(ADR 0034). 로컬 개발 스택과는 Compose 프로젝트 이름이 달라(`kharmine-deploy`) 서로 건드리지 않는다.

- **스테이징(`APP_ENV=stage`):** 서버에 올려 내부에서 확인하는 환경이다(ADR 0037). 지금 쓸 수 있다. TLS 없이 http로 띄우고 실제 시세를 쓸 수 있다. 키는 운영처럼 파일로만 준다.
- **운영(`APP_ENV=prod`):** 아직 뜨지 않는다. 앱의 시작 검사가 출시 게이트 승인, https 주소, 실제 시세, 관리자 2단계 인증을 모두 요구한다. 운영 DB 백업 스크립트도 아직 없다.

### 명령

| 명령 | 동작 |
|---|---|
| `./scripts/ops/deploy.sh` (= `all`) | 검증 → 이미지 빌드 → 배포 |
| `./scripts/ops/deploy.sh verify` | 검증만. 값 파일이 필요 없다 |
| `./scripts/ops/deploy.sh build` | 이미지 5개를 만든다. `IMAGE_REGISTRY`가 있으면 올린다 |
| `./scripts/ops/deploy.sh release` | 이미 만든 이미지로 배포한다. `--tag`로 이전 리비전을 주면 되돌리기 |
| `./scripts/ops/deploy.sh bootstrap-admin` | 최초 관리자(운영자 계정)를 만들고 비밀번호 설정 링크를 한 번 보여 준다. 관리자가 없을 때만 된다 |
| `./scripts/ops/deploy.sh status` | 배포된 서비스 상태 |
| `./scripts/ops/deploy.sh logs [서비스]` | 로그 따라 보기(Ctrl+C로 종료). 예: `logs api` |
| `./scripts/ops/deploy.sh down` | 멈추고 컨테이너를 지운다. **데이터 볼륨(DB, 인증서)은 남는다** |

| 옵션 | 뜻 |
|---|---|
| `--env-file FILE` | 배포 값 파일. 기본 `.env.deploy` |
| `--tag TAG` | 이미지 태그. 기본은 git 리비전이고, 커밋하지 않은 변경이 있으면 `-dirty`가 붙는다 |
| `--context NAME` | 배포 대상 Docker 컨텍스트. 기본은 지금 컨텍스트. 검증은 항상 이 컴퓨터에서 돈다 |
| `--with-infra` | 연습용 S3 호환 저장소와 데모 데이터를 함께 띄운다. `APP_ENV=local`·`test`에서만 된다 |
| `--skip-verify` | `all`에서 검증을 건너뛴다. `APP_ENV=prod`에서는 거부된다 |

`status`·`logs`·`down`·`bootstrap-admin`에도 배포 때와 같은 `--env-file`(연습이면 `--with-infra`도)을 준다. 어떤 구성이 떠 있는지를 값 파일에서 읽기 때문이다.

### 단계별 compose 파일

| 파일 | 언제 쓰이나 |
|---|---|
| `ci.yaml` | `verify`. ARCH 6장의 CI 순서(프런트 타입 → 백엔드 테스트 → 프런트 테스트 → 빌드 → 의존성·비밀값 검사)를 깨끗한 복사본에서 돌린다. `.env`는 복사하지 않는다 |
| `build.yaml` | `build`. 이미지 5개를 git 리비전 태그로 만든다 |
| `deploy.yaml` | `release`. `migrate` → `api`·`admin`·`worker`·`mcp` → `web` 순서로 띄운다. 데모 데이터·개발 계정은 없다 |
| `deploy.mysql.yaml` | 값 파일에 `MYSQL_BUNDLED=true`. MySQL을 같은 Compose 안에 띄운다. 포트는 호스트에 열지 않는다 |
| `deploy.market-data.yaml` | 값 파일에 `MARKET_DATA_PROVIDER=LS_SEC`. 시세 키 파일을 worker에만 연결한다 |
| `deploy.report-storage.yaml` | 값 파일에 `REPORT_STORAGE_CREDENTIALS_FILE`. S3 자격 증명 파일을 api·worker에만 연결한다(AWS 밖의 서버, ADR 0035) |
| `deploy.tls.yaml` | 값 파일에 `TLS_SITE_ADDRESS`. `web` 앞에 TLS 프록시(Caddy)를 두고 호스트에는 80·443만 연다. 스테이징에서는 쓰지 않는다 |
| `infra.yaml` | `--with-infra`. 연습용 S3 호환 저장소와 seed |

어느 파일을 겹칠지는 스크립트가 값 파일을 보고 정한다. 직접 `docker compose -f …`를 칠 필요는 없다.

### 스테이징에 올리기

자체 서버에 MySQL을 같이 띄우고, 리포트 본문은 실제 S3에 두는 구성이다.

> **http로 띄운다.** 로그인 비밀번호, 세션 쿠키, 비밀번호 설정 링크, AI 연결 키가 암호화되지 않은 채 오간다. 같은 네트워크나 중간 경로에서 가로챌 수 있다. 계정은 운영자와 내부 확인자만 쓰고, 다른 곳에서 쓰는 비밀번호를 쓰지 않는다. 운영에서는 https가 필수다.

**1. 서버 준비**

- Docker(Compose v2), git, bash가 있어야 한다. 저장소를 받는다.
- 밖에서 접속할 포트를 연다(공유기라면 포트 포워딩). 아래 예시는 80번이다.

**2. 리포트 버킷과 전용 키**

```bash
# 관리자 권한으로 로그인된 AWS CLI에서. 버전 관리·퍼블릭 차단·암호화·TLS 전용 정책까지 설정한다.
./scripts/ops/aws/create-report-bucket.sh <버킷> <리전> staging
```

IAM에서 이 버킷의 `reports/v1/*`만 다루는 전용 사용자를 만들고 액세스 키를 발급받는다(권한 목록은 ADR 0035). 콘솔 로그인은 주지 않는다. 버킷 없이 띄워도 되지만 그때는 리포트 발행·열람만 503이 된다.

**3. 비밀 파일**

키는 값 파일에 값으로 적지 않고 서버의 파일로 둔다. 위치는 자유이고 아래는 예시다.

| 파일 | 내용 | 받는 컨테이너 |
|---|---|---|
| `/etc/kharmine/secrets/admin_mfa_key` | 관리자 2단계 인증 등록 정보를 암호화하는 키. `openssl rand -hex 24 > …`로 만든다 | admin |
| `/etc/kharmine/secrets/market_data_app_key` | LS증권 앱 키, 값만 한 줄 (`LS_SEC`일 때) | worker |
| `/etc/kharmine/secrets/market_data_app_secret` | LS증권 앱 시크릿, 값만 한 줄 (`LS_SEC`일 때) | worker |
| `/etc/kharmine/secrets/aws_credentials` | AWS 자격 증명 파일 | api, worker |

`aws_credentials`의 모양:

```
[default]
aws_access_key_id = <액세스 키 ID>
aws_secret_access_key = <비밀 액세스 키>
```

컨테이너 안의 앱은 uid 10001로 돈다. 이 사용자가 읽을 수 있어야 한다.

```bash
chown 10001 /etc/kharmine/secrets/*
chmod 400 /etc/kharmine/secrets/*
```

**4. 값 파일**

```bash
cp docker/compose/deploy.env.example .env.deploy    # 커밋되지 않는다. 저장소 밖에 둬도 된다
```

항목마다 설명이 파일 안에 있다. 스테이징에서 채울 곳은 이렇다.

```
APP_ENV=stage
APP_PUBLIC_ORIGIN=http://<호스트 이름>
TLS_SITE_ADDRESS=
WEB_BIND_ADDRESS=0.0.0.0
WEB_HOST_PORT=80
SESSION_COOKIE_SECURE=false

MYSQL_BUNDLED=true
DB_ROOT_PASSWORD=<openssl rand -hex 24>
DB_URL=jdbc:mysql://mysql:3306/kharmine?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
DB_MIGRATION_USERNAME=kharmine_migrate
DB_MIGRATION_PASSWORD=<openssl rand -hex 24>
DB_USERNAME=kharmine_app
DB_PASSWORD=<openssl rand -hex 24>

REPORT_STORAGE_BUCKET=<버킷>
REPORT_STORAGE_REGION=<리전>
REPORT_STORAGE_CREDENTIALS_FILE=/etc/kharmine/secrets/aws_credentials

ADMIN_MFA_REQUIRED=false
ADMIN_MFA_KEY_FILE=/etc/kharmine/secrets/admin_mfa_key

MARKET_DATA_PROVIDER=LS_SEC
MARKET_DATA_APP_KEY_FILE=/etc/kharmine/secrets/market_data_app_key
MARKET_DATA_APP_SECRET_FILE=/etc/kharmine/secrets/market_data_app_secret

ACCOUNT_IMPORT_ENABLED=false
```

- **`APP_PUBLIC_ORIGIN`은 브라우저 주소창에 치는 주소와 같아야 한다.** 80번이 아닌 포트로 열면 포트까지 적는다(예: `http://<호스트 이름>:8088`). 비밀번호 설정 링크가 이 주소로 만들어진다.
- **`APP_ENV=stage`는 이 서버의 계정이 모두 운영자와 내부 확인자뿐이라는 뜻이다(ADR 0037).** 그래서 localhost가 아닌 주소에서도 실제 시세(`LS_SEC`)를 쓸 수 있다. 약관 확인(GATE-02·05) 전에는 실제 시세를 외부 사용자에게 보여 주지 않으니, 외부 사람의 계정을 만들지 않는다. 모의 시세로 띄우려면 `MARKET_DATA_PROVIDER=MOCK`으로 두고 키 파일 두 줄은 뺀다.
- 스테이징에서도 키를 값 파일에 값으로 적으면 시작이 막힌다. `*_FILE` 위치로만 준다. `DEV_SEED_USER_PASSWORD`·`BOOTSTRAP_ADMIN_*`·`REPORT_STORAGE_ENDPOINT`도 넣지 않는다(개발 환경용이다).
- 계좌 불러오기는 개발 환경의 localhost에서만 켤 수 있다. 스테이징에서는 `false`이고 화면에 버튼이 나오지 않는다.
- DB 계정 이름과 `DB_PASSWORD`는 영문·숫자·밑줄만 쓴다. `DB_PASSWORD`는 16자 이상이어야 뜬다. DB 계정은 **처음 뜰 때 한 번만** 이 값으로 만들어진다. 나중에 값 파일의 비밀번호만 바꾸면 접속이 안 된다.
- `MYSQL_BUNDLED=true`로 띄운 뒤 `false`로 바꿔 배포하면 DB 컨테이너가 내려간다(데이터 볼륨은 남는다). DB는 그 서버의 볼륨 하나에만 있고 백업 스크립트는 아직 없다.

**5. 배포**

```bash
./scripts/ops/deploy.sh --env-file .env.deploy
```

검증(10~15분)이 통과하면 이미지를 만들고 띄운다. 끝나면 서비스 상태와 주소가 나온다.

**6. 최초 관리자**

배포한 서버에는 데모 사용자도 관리자도 없고 가입 화면도 없다. 첫 운영자 계정은 명령으로 만든다. 운영자 계정은 관리자 페이지 전용이고 서비스 회원 계정과 따로다(ADR 0039).

```bash
./scripts/ops/deploy.sh bootstrap-admin --env-file .env.deploy
```

이메일과 이름을 묻고(비밀번호는 묻지 않는다) **비밀번호 설정 링크**(`<주소>/admin/password#token=…`)를 한 번 보여 준다. 그 링크를 브라우저에서 열어 비밀번호를 정한 뒤 `<주소>/admin/login`으로 들어간다.

- 권한을 관리할 수 있는 활성 운영자가 한 명도 없을 때만 된다. 있으면 거부한다. 그때는 관리자 페이지의 **권한 › 운영자**에서 만든다.
- **이전 버전에서 올린 서버**는 예전 관리자 계정이 회원으로만 남으므로, 올린 뒤 이 명령을 다시 실행해 운영자를 만든다.
- 링크는 24시간 동안 한 번만 쓸 수 있다. 잃어버렸거나 만료됐으면 같은 이메일로 명령을 다시 실행한다.
- 링크가 터미널 기록에 남으니 쓴 뒤 화면을 지운다.

**7. 사용자 계정**

서비스에 로그인할 회원 계정은 운영자가 어드민의 **사용자 › 계정 만들기**에서 만든다(본인이 서비스를 쓸 계정도 여기서 만든다). 절차는 4장의 "[사용자 계정 만들기](#사용자-계정-만들기)"와 같다.

### 운영으로 올릴 때 달라지는 것

지금은 뜨지 않는다. 아래가 모두 갖춰져야 시작 검사를 통과한다.

| 항목 | 값 |
|---|---|
| 환경 | `APP_ENV=prod`(스테이징의 `stage` 대신), `PRODUCTION_READINESS_APPROVED=true`(출시 게이트를 모두 승인한 뒤) |
| 주소 | `APP_PUBLIC_ORIGIN=https://<호스트 이름>`, `TLS_SITE_ADDRESS=<호스트 이름>`, `SESSION_COOKIE_SECURE=true`. `WEB_*` 값은 쓰이지 않는다 |
| 관리자 | `ADMIN_MFA_REQUIRED=true` |
| 시세 | `MARKET_DATA_PROVIDER=LS_SEC`(모의 시세로는 뜨지 않는다) |
| 키 | 환경변수에 값으로 넣으면 시작이 막힌다. 파일 위치로만 준다 |

- TLS는 Caddy 프록시가 끝낸다. 밖에서 그 서버의 **80·443**으로 들어올 수 있어야 인증서가 나오고, 인증서는 무료 발급처에서 받아 자동으로 갱신된다.
- 커밋하지 않은 변경이 있으면 운영 이미지를 만들지 않는다. `--with-infra`와 `--skip-verify`도 거부된다.
- 운영 DB 백업과 출시 게이트 승인이 남아 있다.

### 새 버전 올리기와 되돌리기

```bash
git pull
./scripts/ops/deploy.sh --env-file .env.deploy                       # 검증 → 빌드 → 배포
./scripts/ops/deploy.sh release --env-file .env.deploy --tag <태그>   # 이전 리비전으로 되돌리기
```

- **다시 올려도 남는 것:** DB 데이터(계정·보유·리포트)와 로그인 세션. MySQL 볼륨은 그대로 두고 앱 컨테이너만 새 이미지로 바꾼다. 새 마이그레이션이 있으면 앱이 뜨기 전에 `migrate`가 적용한다.
- **`.env.deploy` 값만 바꿨을 때**(포트·주소 등)는 코드가 그대로이므로 `./scripts/ops/deploy.sh release --env-file .env.deploy`만 하면 된다. 검증과 빌드를 다시 하지 않는다.
- **운영자 계정은 다시 만들지 않는다.** `bootstrap-admin`은 처음 한 번만 한다. 운영자가 이미 있으면 거부된다.
- 배포가 끝나면 바로 전 태그와 되돌리기 명령을 보여 준다. 이전 이미지가 그 서버에 남아 있어야 한다.
- **DB 마이그레이션은 되돌리지 않는다.** 이전 리비전이 새 스키마에서 도는지 먼저 확인한다.
- 컨테이너를 다시 만드는 동안 잠깐 끊긴다(무중단이 아니다).
- 시세 키를 바꿨으면 파일을 교체한 뒤 다시 `release`한다(Runbook 6장).

### 다른 컴퓨터에서 서버로 보내기

```bash
docker context create kharmine-server --docker "host=ssh://<계정>@<서버>"
./scripts/ops/deploy.sh --env-file .env.deploy --context kharmine-server
```

검증은 이 컴퓨터에서, 이미지 빌드와 실행은 서버의 Docker에서 된다. 값 파일의 `*_FILE`은 **서버의** 경로다. 레지스트리를 쓰려면 값 파일에 `IMAGE_REGISTRY=<주소>/`를 적는다. 이때는 이 컴퓨터에서 만들어 올리고 서버가 받아 간다.

### 연습: 이 컴퓨터에서 배포 흐름 확인

외부 서버·키 없이 배포 구성을 그대로 띄워 본다. 값 파일에 아래처럼 적고 `--with-infra`를 붙인다.

```
APP_ENV=local
APP_PUBLIC_ORIGIN=http://localhost:8098
WEB_HOST_PORT=8098
SESSION_COOKIE_SECURE=false
ADMIN_MFA_REQUIRED=false
ADMIN_MFA_KEY_FILE=<아무 무작위 값이 든 파일의 절대 경로>
MARKET_DATA_PROVIDER=MOCK
DB_URL=jdbc:mysql://mysql:3306/kharmine?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
DB_ROOT_PASSWORD=<무작위 값>
DB_MIGRATION_USERNAME=kharmine_migrate
DB_MIGRATION_PASSWORD=<무작위 값>
DB_USERNAME=kharmine_app
DB_PASSWORD=<무작위 값>
REPORT_STORAGE_BUCKET=kharmine-reports-rehearsal
REPORT_STORAGE_REGION=us-east-1
REPORT_STORAGE_ENDPOINT=http://objectstore:8333
OBJECTSTORE_ACCESS_KEY=<무작위 값>
OBJECTSTORE_SECRET_KEY=<무작위 값>
DEV_SEED_USER_PASSWORD=<무작위 값, 12자 이상>
```

```bash
./scripts/ops/deploy.sh --env-file <연습 값 파일> --with-infra
./scripts/ops/deploy.sh bootstrap-admin --env-file <연습 값 파일> --with-infra
./scripts/ops/deploy.sh down --env-file <연습 값 파일> --with-infra
```

https까지 보려면 `TLS_SITE_ADDRESS=localhost`, `APP_PUBLIC_ORIGIN=https://localhost`, `SESSION_COOKIE_SECURE=true`를 적는다. 자체 서명 인증서로 뜨므로 브라우저 경고가 나온다. 80·443이 쓰이고 있으면 `TLS_HTTP_PORT`·`TLS_HTTPS_PORT`로 바꾼다.

### 배포가 막혔을 때

| 증상 | 확인할 것 |
|---|---|
| `배포 값 파일이 없습니다` | `--env-file`의 경로. 기본은 저장소 루트의 `.env.deploy` |
| `required variable … is missing a value` | 값 파일에 그 항목이 비어 있다. `deploy.env.example`의 설명을 본다 |
| `Startup blocked by the readiness guard: …` | 뒤에 나온 사유 코드를 본다. 스테이징: `PLAINTEXT_KEY_CONFIGURED`(키를 값으로 적음), `DEVELOPMENT_ACCOUNT_CONFIGURED`(`DEV_SEED_USER_PASSWORD`·`BOOTSTRAP_ADMIN_PASSWORD`가 있음), `LOCAL_REPORT_STORAGE_ENDPOINT`, `DEFAULT_OR_WEAK_DB_PASSWORD`(16자 미만), `ACCOUNT_IMPORT_NOT_APPROVED`(계좌 불러오기를 켬). 개발 환경(`local`)을 공개 주소로 띄움: `LIVE_MARKET_DATA_NOT_APPROVED_FOR_PUBLIC_ORIGIN`(`APP_ENV=stage`로 바꾼다). 운영: `PUBLIC_ORIGIN_NOT_HTTPS`, `MOCK_MARKET_DATA`, `ADMIN_MFA_NOT_REQUIRED`, `RELEASE_GATES_NOT_APPROVED`, `PLAINTEXT_KEY_CONFIGURED`(키를 값으로 적음), `LOCAL_REPORT_STORAGE_ENDPOINT` 등 |
| `SECRET_NOT_FOUND`·`SECRET_NOT_READABLE` | `*_FILE`의 경로가 서버에 있는지, uid 10001이 읽을 수 있는지 |
| 로그인이 되는데 바로 풀림 | http인데 `SESSION_COOKIE_SECURE=true`다. 스테이징은 `false`로 둔다 |
| 비밀번호 설정 링크가 엉뚱한 주소로 나옴 | `APP_PUBLIC_ORIGIN`이 실제 접속 주소(포트 포함)와 다르다. 고친 뒤 다시 `release`한다 |
| `bootstrap-admin`이 거부됨 | 이미 활성 관리자가 있다. 계정은 어드민 화면에서 만든다 |
| 인증서가 안 나옴(운영) | 밖에서 80·443으로 들어오는지, `TLS_SITE_ADDRESS`가 그 서버를 가리키는지. `logs proxy`를 본다. 발급처의 주간 한도에 걸리면 며칠 뒤 다시 된다 |
| 리포트 발행이 503 | `logs api`. 버킷 이름·리전, 자격 증명 파일의 모양과 권한 |
| `migrate`가 DB 접속 실패 | 계정이 만들어진 뒤 값 파일의 DB 비밀번호를 바꾸지 않았는지 |
| 로그인 실패 제한이 모두에게 한꺼번에 걸림 | Docker가 접속자 주소를 바꿔 넘기는 환경(Docker Desktop 등)이다. 리눅스 서버의 기본 설정에서는 접속자별로 나뉜다 |

## 구조

```text
backend/    Gradle 모듈 5개: common(라이브러리) · core(api) · admin · worker · mcp(AI 연결)
frontend/   React 19 + TypeScript + Vite, e2e/는 Playwright
docker/     로컬 컨테이너 초기화 스크립트, compose/(배포 파이프라인 단계별 compose 파일)
scripts/    dev/(개발: dev-init, run, build, verify, scan, bootstrap-dev-user, reset-dev-data, live-contract, perf/, backup/) · ops/(운영: deploy, aws/)
spec/ ui/   기준 문서와 와이어프레임
docs/       진행표, ADR, 의존성 근거, 아키텍처 요약, 테스트 결과, OpenAPI, 쿼리 계획, 위협 모델, Runbook
```

기준 문서와 작업 규칙은 [`CLAUDE.md`](CLAUDE.md)를 본다.
