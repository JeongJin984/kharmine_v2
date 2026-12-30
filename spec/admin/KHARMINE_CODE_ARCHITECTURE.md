# Kharmine 어드민 코드 아키텍처

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 어드민 구현만 다룬다. 스택·저장소 구조·보안 구현·배치 엔진은 `../core/KHARMINE_CODE_ARCHITECTURE.md`.

---

## 1. 어드민 구현

규칙은 같은 폴더 `KHARMINE_SPEC.md`, 테이블은 같은 폴더 `KHARMINE_DB.md`(배치 테이블은 코어 DB 9장: `job_*` 업무 큐 + `BATCH_*` 메타데이터), 화면·폼 라우트는 같은 폴더 `KHARMINE_WEB.md`.

- **권한 레지스트리:** 권한 코드·기본 역할·기본 그룹(`GROUP_MEMBERS`, `GROUP_OPERATORS`)은 Flyway 마이그레이션으로 넣고 `built_in=true`. 권한 판정 코드에 ADMIN 와일드카드·무조건 허용 분기를 두지 않는다.
- **권한 캐시:** admin 앱은 매 요청 `operator_account.account_status`와 그 운영자의 권한(`operator_group_member` → 그룹 역할 → 권한)을 DB에서 다시 읽는다(`OperatorStateFilter`). 회원은 `app_user`와 `user_group_member`로 같은 방식이다. 권한을 캐시하면 키에 `authorization_version`을 포함한다. 역할 권한·그룹 역할·그룹 멤버가 바뀌면 영향받는 운영자·회원의 `authorization_version`을 같은 트랜잭션에서 올린다.
- **계정 분리(ADR 0039):** 운영 유스케이스의 작업자는 항상 운영자 계정이다(`OperatorGuard`가 `operator_account`와 운영자 권한으로 확인). `GROUP_MEMBERS`에는 회원만, 그 밖의 그룹에는 운영자만 넣는다(유스케이스에서 막는다).
- **마지막 관리자 보호:** 운영자 권한에 영향을 주는 트랜잭션(그룹·역할 변경, 운영자 정지, 2단계 인증 초기화)은 먼저 `iam_guard`(singleton) 행을 `SELECT … FOR UPDATE`로 잠그고, 변경 후 활성 `iam:manage` 보유 **운영자** 수를 센다. 0이면 롤백하고 `409 LAST_IAM_ADMIN_REQUIRED`. 회원의 정지·탈퇴는 세지 않는다.
- **재인증:** 세션에 마지막 재인증 시각을 두고 5분이 지났으면 `403 REAUTHENTICATION_REQUIRED`.
- **세션 추적:** 회원 세션은 `user_session_activity`, 운영자 세션은 `operator_session_activity`에 기록한다. `last_seen_at`은 분당 최대 1회 갱신. heartbeat는 탭이 보일 때만 보내고 인증이 필요하다. 관리 화면에는 세션 ID 원문 대신 별도 관리용 ID를 쓴다. 이메일 검색어는 평문으로 로그에 남기지 않는다.
- **감사 로그:** `audit_log`에 append-only로 쓰고, 애플리케이션 DB 계정에 UPDATE·DELETE 권한을 주지 않는다. 전후 값은 마스킹한 요약(`sanitized_before/after`)만. 작업자 종류는 `USER`·`OPERATOR`·`SYSTEM`이고 운영 유스케이스는 `OPERATOR`(`actor_operator_id`)로 남긴다.
- **배치 설정:** connect/response timeout(5초/30초)은 운영 설정 파일 전용. 요청마다 설정 버전·파라미터 사본을 저장한다(코어 아키텍처 12.1).
- **실행 기록 상세:** 원래 요청 ID, 대상별 task ID, Spring `JobExecution` ID(SPRING_BATCH 작업만)를 함께 보여 준다. 단계별 결과·건수는 `BATCH_STEP_EXECUTION`을 `JobRepository`로 읽는다(직접 SQL 조회 금지). 실행 ID와 task ID를 혼용하지 않는다. 내부 로그도 마스킹.
- **최초 관리자:** 운영자 계정을 만든다(`OperatorProvisioningService.inviteFirstOperator`). 로컬은 `.env`의 `BOOTSTRAP_ADMIN_*`(seed, `LocalAdminSeeder`) 또는 `scripts/dev/bootstrap-dev-user.sh`(대화형 입력)로 비밀번호까지 정해 만들고, 배포된 스택은 `scripts/ops/deploy.sh bootstrap-admin`(core 이미지의 `first-operator` 프로필)이 일회용 링크를 출력한다. `iam:manage`를 가진 활성 운영자가 없을 때만 된다.

## 2. Admin 화면 (Thymeleaf)

- **결정 (jay, 2026-12-21):** Admin은 React를 쓰지 않고 **Thymeleaf 서버 렌더링**으로 간단하게 만든다. 별도 프런트 빌드·JSON Admin API 없음.
- **위치:** `backend/admin/` 실행 앱 모듈(Spring Boot, 컨트롤러 + `templates/admin/**`). common에만 의존하고 별도 프로세스로 `/admin/**`를 서빙한다(jay 2026-12-21, 사용자 API 앱과 분리). 리버스 프록시가 `/admin/*`를 이 앱으로 보내 같은 출처를 유지한다. S3·시세 제공자 권한이 없다. common의 유스케이스를 직접 호출하고 Controller에 업무 계산을 두지 않는다.
- **로그인·세션(ADR 0039):** admin 앱은 운영자 계정(`operator_account`)만 로그인시킨다(`OperatorAuthenticationService`). 실패 문구·요청 제한·세션 회전 규칙은 회원 로그인과 같고 실패 횟수는 따로 센다. 세션 쿠키는 `KHARMINE_ADMIN_SESSION`(경로 `/admin`)으로 서비스의 `KHARMINE_SESSION`(경로 `/`)과 다르다. 세션에 담는 주체는 `AuthenticatedOperator`이고, 주체가 운영자가 아닌 세션(예: 회원 세션)은 `OperatorStateFilter`가 비로그인으로 처리한다. 한쪽에서 로그인해도 다른 쪽은 로그인되지 않는다. Spring Session의 `SPRING_SESSION` 테이블은 두 앱이 같이 쓰고(쿠키와 주체 종류로 나눈다), 유휴·절대 만료 설정은 common 설정 파일에서 함께 받는다. 운영자 세션을 끊을 때는 `operator_session_activity`에 기록된 세션만 지운다.
- **보안:** `/admin/**`용 `SecurityFilterChain`에서 `/admin/**`용 `SecurityFilterChain`에서 `admin:access` + 메서드별 권한을 검사한다. Thymeleaf 폼은 CSRF 숨김 필드를 자동으로 넣는다. 응답 `Cache-Control: no-store`.
- **폼 처리:** 조회는 GET, 변경은 폼 POST → 처리 후 리다이렉트(PRG) + flash 메시지. HTML 폼이라 PUT·PATCH·DELETE는 쓰지 않는다. 한 번만 보여 주는 비밀(MFA 복구 코드, 비밀번호 설정 링크)만 POST 응답에서 바로 그린다(flash는 세션 테이블에 평문으로 남는다).
- **회원 계정 생성·비밀번호 설정 링크(ADR 0036):** 유스케이스는 common `application`에 두고 admin 컨트롤러가 부른다. 계정을 `PENDING_VERIFICATION`으로 만들고 `GROUP_MEMBERS`에 넣은 뒤 토큰을 발급하는 것까지 한 트랜잭션이다. 링크는 `APP_PUBLIC_ORIGIN`으로 만든다(admin 앱도 이 값을 받는다). 토큰 원문은 응답 화면에만 쓰고 모델 밖(세션·감사 로그·애플리케이션 로그·제출 토큰 기록)에 두지 않는다. 같은 제출 토큰으로 다시 내면 계정을 또 만들지 않고, 링크는 다시 보여 주지 않는다(필요하면 새로 발급한다).
- **운영자 계정 생성·비밀번호 설정 링크(ADR 0039):** 유스케이스는 common `application/operator`의 `OperatorProvisioningService`와 `IamAdminService`(권한·사유·감사)다. 운영자 계정을 `PENDING_VERIFICATION`(비밀번호 해시 없음)으로 만들고 토큰을 발급하는 것까지 한 트랜잭션이고, 그룹에는 넣지 않는다. 링크는 `<APP_PUBLIC_ORIGIN>/admin/password#token=…`이다. 토큰 해시는 `operator_password_token`에 두고 24시간·일회용이며, 새로 발급하면 앞의 토큰을 못 쓰게 한다. 비밀번호 설정 화면(`/admin/password`)은 로그인 없이 열리고, 토큰은 주소 조각에 있어 서버로 오지 않으므로 화면의 스크립트가 숨김 필드로 옮긴 뒤 주소에서 지운다(이 화면만 스크립트가 필요하다). 비밀번호를 정하면 계정이 `ACTIVE`가 되고 그 운영자의 세션이 모두 끊긴다.
- **중복 제출:** 폼마다 일회용 제출 토큰(숨김 필드)을 넣어 같은 토큰은 한 번만 처리한다(JSON API의 `Idempotency-Key` 대신).
- **낙관적 잠금:** 수정 폼에 `version` 숨김 필드를 넣고, 다르면 저장하지 않고 "다른 사람이 먼저 바꿨습니다"와 최신 값을 다시 보여 준다(JSON API의 `If-Match` 대신).
- **재인증:** 재인증이 필요한 동작은 `/admin/reauthenticate?returnTo=…`로 보낸 뒤 원래 화면으로 돌아온다.
- **MFA:** `ADMIN_MFA_REQUIRED=true`면 접근 규칙이 권한과 함께 세션의 확인 표시를 본다(ADR 0018). 확인 전에는 `/admin/mfa`, `/admin/mfa/setup`, `/admin/reauthenticate`만 열린다. 암호화 키는 `ADMIN_MFA_KEY_REF`(`file:` 경로)로 admin에만 준다. `prod`에서 꺼져 있으면 시작을 막는다.
- **출력:** 사용자 입력은 `th:text`로만 출력하고 `th:utext`는 쓰지 않는다. 정지 등 위험 동작의 확인 대화상자, 실행 중 작업의 자동 새로고침 정도만 최소한의 바닐라 JS로 처리한다(외부 CDN 금지).
- **레이아웃:** 공통 레이아웃 템플릿 1개(상단 메뉴는 보유 권한에 따라 서버에서 렌더링), 목록은 서버 페이지네이션.

## 3. 마일스톤

| M | 작업 | 완료 기준 |
|---|---|---|
| M1 (코어 M1에 포함) | 그룹·역할·권한 레지스트리, 계정 생성·비밀번호 설정 링크, 사용자 상태·정지·세션 폐기, 관리자 초기화, 마지막 관리자 보호 동시성 테스트 | AT-06~08, 10, 52~53, 119~121 |
| M5 Admin | Thymeleaf 레이아웃·폼 처리 공통, 시세 현황·종목 매핑 화면, 실행 이력·실패 재시작·수동 시세 갱신·재계산·dry-run UI, 스케줄 설정·이력, 사용자·세션·그룹·역할·신고·감사 화면, 운영 문서·복구 절차·관찰 지표 | AT-44, 52, 61~62, 요청→task→execution 이력 연결, batch:run·batch:configure 분리, 만능 관리자 API 없음, 워커 종료·중복 실행·시세 키 만료 장애 테스트 |

전체 마일스톤 순서는 코어 아키텍처 9장.
