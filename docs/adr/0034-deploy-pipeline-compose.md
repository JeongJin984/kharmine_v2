# ADR 0034: 배포 파이프라인을 compose 파일로 나눈다

- **ID:** ADR-0034 (2026-12-29, jay 요청: CI/CD 파이프라인을 `docker/compose`에 compose 파일로 나누고 `deploy` 스크립트를 sh·bat로 둔다. 나누는 방법은 아래와 같이 정했다.)
- **배경:** 검증은 `verify.sh`, 이미지는 `build.sh --images`, 실행은 `run.sh`로 흩어져 있었고 모두 로컬 개발용 `compose.yaml` 하나에 기대고 있었다. 배포용 구성은 없었다. CI 서비스(GitHub Actions 등)는 쓰지 않는다.

## 선택

1. **단계마다 파일 하나.** `docker/compose/ci.yaml`(검증), `build.yaml`(이미지), `deploy.yaml`(배포). 겹쳐 쓰는 파일: `deploy.market-data.yaml`(LS_SEC일 때 시세 키), `deploy.mysql.yaml`(같은 서버의 MySQL), `deploy.report-storage.yaml`(S3 자격 증명 파일, ADR 0035), `deploy.tls.yaml`(TLS 프록시), `infra.yaml`(연습용 저장소·메일함·seed). 어느 것을 겹칠지는 옵션이 아니라 env 파일의 값으로 정한다(`infra.yaml`만 `--with-infra`).
2. **검증은 깨끗한 복사본에서.** 작업 트리를 읽기 전용으로 붙여 볼륨에 복사한 뒤 그 안에서 돌린다. `.env`는 복사하지 않는다. 순서는 ARCH 6장의 CI 순서다. 통합 테스트(Testcontainers)를 위해 backend 단계에만 Docker 소켓을 준다.
3. **이미지 태그는 git 리비전.** 움직이는 태그를 쓰지 않는다. 운영 이미지는 커밋된 리비전으로만 만든다. 되돌리기는 이전 태그로 `release`.
4. **배포는 이미지 받아 띄우기만.** `deploy.yaml`은 빌드·seed·개발 계정·저장소 키가 없다. 순서는 migrate → api·admin·worker·mcp → web. 호스트에는 web 포트만 연다.
5. **비밀값:** 2단계 인증 키와 시세 키는 배포 대상 호스트의 파일을 `/run/secrets`로 연결한다. env 파일에는 위치만 적는다. S3 자격 증명은 주지 않는다(IAM 역할). AWS 밖의 서버에서는 `deploy.report-storage.yaml`로 자격 증명 파일을 연결한다(ADR 0035). 운영 조건은 앱의 시작 검사(`ProductionReadinessGuard`)가 그대로 막는다.
6. **대상:** 지금 Docker 컨텍스트, 또는 `--context`로 준 컨텍스트. 레지스트리가 있으면 여기서 만들어 올리고, 없으면 대상 Docker에서 바로 만든다.
7. **TLS는 Caddy 프록시가 끝낸다(jay 2026-12-29: 운영은 TLS를 쓴다).** `TLS_SITE_ADDRESS`가 있으면 `web` 앞에 `caddy:2.11.9-alpine`을 두고 호스트에는 80·443만 연다. 인증서는 무료 발급처(Let's Encrypt, 안 되면 ZeroSSL)에서 받아 자동 갱신한다. `web`의 nginx는 프록시와 둘만 있는 망(`edge`)에서 온 `X-Forwarded-For`·`X-Forwarded-Proto`만 믿고(`TRUSTED_PROXY`), 그 밖에서는 지금처럼 무시한다. 운영의 https·보안 쿠키 조건(AT-57)은 바꾸지 않았다.
8. **MySQL은 같은 서버에 띄울 수 있다(jay 2026-12-29).** `MYSQL_BUNDLED=true`면 `deploy.mysql.yaml`이 겹친다. 호스트에 포트를 열지 않고 데이터는 `mysql-data` 볼륨에 둔다. 옵션으로 하지 않은 것은, 옵션을 빠뜨린 배포가 DB 컨테이너를 지우지 않게 하려는 것이다.
9. **로컬 개발 구성은 그대로.** 루트 `compose.yaml`과 `run.sh`·`build.sh`·`verify.sh`는 바꾸지 않았다. `frontend/nginx.conf`는 이미지가 뜰 때 `TRUSTED_PROXY`를 채우는 템플릿이 됐고, 기본값(아무도 믿지 않음)에서는 동작이 같다.

## 대안

- **루트 `compose.yaml`을 옮겨 나눈다:** 스크립트·문서·ARCH 6장이 모두 그 위치를 가리킨다. 얻는 것 없이 많이 바뀐다.
- **CI 서비스의 워크플로 파일:** 요청이 compose였고, 외부 서비스 없이 어디서나 같은 방식으로 돈다.

## 영향

- 같은 서비스 정의가 `compose.yaml`과 `deploy.yaml`에 따로 있다. 서비스나 환경변수를 더하면 둘 다 고친다.
- 브라우저 E2E는 `ci.yaml`에 없다(떠 있는 스택과 같은 출처가 필요). `verify.sh --compose`로 돌린다. 커밋하지 않은 변경의 비밀값 검사도 `scan.sh`에만 있다.
- 무중단 교체가 아니다. 컨테이너를 다시 만드는 동안 잠깐 끊긴다(프로세스를 하나씩만 띄운다, D-01).
- 운영 배포는 해 보지 않았다. TLS는 `localhost`의 자체 서명 인증서로만 확인했고, 실제 주소의 인증서 발급은 대상 서버에서 80·443이 열려야 확인할 수 있다.
- Docker가 접속자 주소를 바꿔 넘기는 환경(Docker Desktop, userland proxy)에서는 모든 접속이 같은 주소로 보여 로그인 요청 제한이 접속자별로 나뉘지 않는다. 리눅스 서버의 기본 설정에서는 실제 주소가 넘어온다.
- 같은 서버의 MySQL은 볼륨 하나에만 있다. 디스크가 망가지면 원장이 사라진다. 이 배포 구성의 DB를 주기적으로 백업하는 스크립트는 아직 없다(`scripts/dev/backup/verify-restore.sh`는 로컬 스택의 복구 검증용이다). 운영 전에 만들어야 한다.
- 메일은 보내지 않는다(ADR 0036, jay 2026-12-30). 하루 전에 넣었던 SMTP 로그인 설정과 `deploy.mail.yaml`은 뺐다.
- 최초 관리자는 `deploy.sh bootstrap-admin`으로 만든다(ADR 0036). 가입 화면이 없어 배포 직후에는 계정이 하나도 없다.
- DDNS 서버는 스테이징으로 쓴다(jay 2026-12-30): `APP_ENV=local`, TLS 없이 http, 실제 시세는 `LIVE_MARKET_DATA_INTERNAL_ONLY=true`일 때만(ADR 0037). http에서는 비밀번호·세션 쿠키·비밀번호 설정 링크가 암호화 없이 오간다. `deploy.tls.yaml`은 운영용으로 남겨 둔다.

## 되돌리기

`docker/compose/`, `scripts/ops/deploy.sh`, `scripts/ops/deploy.bat`, README의 "배포 파이프라인" 절을 지운다. `frontend/nginx.conf`와 `frontend/Dockerfile`의 `TRUSTED_PROXY` 부분은 그대로 둬도 동작이 같다.

**관련 요구사항:** ARCH 3장(배포 구조)·6장(CI, 환경변수)·8장(비밀값), AT-57.
