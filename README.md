# Kharmine

여러 계좌에 흩어진 보유 자산을 직접 기록하고, 목적별 포트폴리오의 목표 비중 대비 이탈을 시세로 보여 주는 웹 앱. 매매·주문 기능은 없다.

현재 **M1(인증·소유권, 어드민 IAM)** 까지 되어 있다. 가입·이메일 확인·로그인·비밀번호 재설정·세션 관리와 Admin 로그인이 동작하고, 계좌·포트폴리오 화면은 아직 없다. 진행 상황은 [`docs/implementation-status.md`](docs/implementation-status.md).

## 필요한 것

- Docker (Compose v2), Git Bash 등 bash 셸
- 테스트·빌드를 직접 돌리려면 JDK 17 이상(Java 21 툴체인은 Gradle이 내려받음)과 Node 24
- 외부 키는 필요 없다

## 로컬 실행

```bash
./scripts/dev-init.sh          # .env 생성(비밀값 무작위). 이미 있으면 값은 그대로 두고 새 항목만 덧붙임
./scripts/run.sh up --build    # mysql → migrate → seed → api·admin·worker → web, mailpit, objectstore
./scripts/run.sh down          # 멈추기(데이터는 남음)
```

Windows `cmd`에서는 `scripts\run.bat`, `scripts\build.bat`을 쓴다.

| 주소 | 내용 |
|---|---|
| http://localhost:8088 | 웹(같은 출처로 `/api/v1`, `/admin` 프록시) |
| http://localhost:8080/actuator/health | api 상태 |
| http://localhost:8081/actuator/health | admin 상태 |
| http://localhost:8025 | Mailpit(로컬 메일함) |

모든 포트는 `127.0.0.1`에만 열린다. 포트를 바꾸려면 `.env`의 `*_HOST_PORT`를 고친다.

- **데모 사용자:** 띄울 때마다 `demo-a@example.com`, `demo-b@example.com`이 없으면 만들어진다. 비밀번호는 `.env`의 `DEV_SEED_USER_PASSWORD`(무작위 생성)다.
- **가입 메일:** 로컬에서는 Mailpit(http://localhost:8025)으로 온다.
- `./scripts/bootstrap-dev-user.sh`: 최초 관리자 계정을 만든다(이메일·닉네임·비밀번호를 대화형으로 입력). 그 뒤 http://localhost:8088/admin/login 에서 로그인한다.
- **관리자를 `.env`로 만들기:** `.env`의 `BOOTSTRAP_ADMIN_EMAIL`, `BOOTSTRAP_ADMIN_NICKNAME`(2~20자), `BOOTSTRAP_ADMIN_PASSWORD`(12~128자)를 셋 다 채우면 띄울 때 관리자 계정이 만들어진다. 계정이 이미 있으면 비밀번호는 바뀌지 않는다. 비밀번호가 평문으로 남으니 로컬 전용 값만 쓴다(ADR 0009).
- `./scripts/build.sh`: 실행 JAR과 프런트 정적 파일을 만든다(`--images`면 컨테이너 이미지).
- `./scripts/reset-dev-data.sh`: 로컬 컨테이너와 데이터 볼륨을 모두 지운다(확인 입력 필요).

## 검증

```bash
./scripts/verify.sh             # 프런트 타입·테스트·빌드, 백엔드 단위·MySQL 통합 테스트
./scripts/verify.sh --compose   # 위에 더해, 떠 있는 Compose 서비스 상태 확인과 브라우저 E2E(Playwright)
```

백엔드 통합 테스트는 Testcontainers로 `mysql:9.7.4`를 띄우므로 Docker가 켜져 있어야 한다.

개별 실행:

```bash
cd backend && ./gradlew check
cd frontend && npm ci && npm run typecheck && npm test && npm run build
```

## 구조

```text
backend/    Gradle 모듈 4개: common(라이브러리) · core(api) · admin · worker
frontend/   React 19 + TypeScript + Vite
docker/     로컬 컨테이너 초기화 스크립트
scripts/    dev-init, verify, bootstrap-dev-user, reset-dev-data
spec/ ui/   기준 문서와 와이어프레임
docs/       진행표, ADR, 의존성 근거, 아키텍처 요약, 테스트 결과
```

기준 문서와 작업 규칙은 [`CLAUDE.md`](CLAUDE.md)를 본다.
