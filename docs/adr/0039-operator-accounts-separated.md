# ADR 0039: 운영자 계정을 서비스 회원 계정과 완전히 분리

- **ID:** ADR-0039 (2026-12-30) — 사용자 요청("관리자 페이지랑 서비스 페이지는 계정 분리해"), 범위는 같은 날 질문으로 확정
- **배경:** 지금까지는 계정이 하나였다. 회원 계정(`app_user`)이 `GROUP_OPERATORS` 같은 운영 그룹에 들어가면 관리자 페이지도 쓸 수 있었고, 세션 쿠키(`KHARMINE_SESSION`)를 core 앱과 admin 앱이 공유해 한쪽에서 로그인하면 양쪽에 모두 로그인됐다(admin ARCH 2장). 그래서 서비스에서 쓰던 세션이나 비밀번호가 새면 관리자 페이지까지 열렸고, 운영자가 서비스를 쓰는 동안에도 운영 권한이 붙은 세션이 살아 있었다.
- **사용자 결정 (2026-12-30):**
  1. **분리 수준 = 테이블까지 완전 분리.** 운영자 계정은 자기 테이블·로그인·세션 쿠키·2단계 인증·비밀번호 설정 토큰을 따로 가진다. 같은 이메일이 양쪽에 있어도 서로 관계없는 두 계정이다.
  2. **기존 관리자 = 회원으로 남기고 운영자는 새로 만든다.** 운영 그룹에 들어 있던 회원 계정은 회원으로 남고 운영 그룹에서 빠진다. 운영자 계정은 새로 만든다.
  3. **운영자 계정 만들기 = 서버 명령 + 관리자 페이지.** 첫 운영자는 서버 명령으로, 그다음부터는 `iam:manage`를 가진 운영자가 관리자 페이지에서 만든다(재인증·사유·감사 로그, 일회용 비밀번호 설정 링크).
- **선택:**
  1. **테이블 (Flyway V0091~V0095):** `operator_account`(이메일·이름·비밀번호 해시·상태), `operator_group_member`(그룹 소속), `operator_password_token`(비밀번호 설정 링크의 토큰 해시), `operator_session_activity`(세션 관리 정보), `operator_mfa`·`operator_mfa_recovery_code`(2단계 인증). 회원 계정에 묶여 있던 `user_mfa`·`user_mfa_recovery_code`는 지운다(등록 정보를 옮기지 않는다. 운영자는 새 계정으로 다시 등록한다).
  2. **그룹:** 그룹·역할·권한 표는 그대로 쓴다. **`GROUP_MEMBERS`에는 회원만, 그 밖의 그룹에는 운영자만 속한다.** 운영자의 권한 = `operator_group_member`로 속한 그룹 역할 권한의 합집합. 회원 계정은 운영 그룹에 넣을 수 없고, 운영자는 회원 그룹에 넣을 수 없다. V0097이 회원 계정의 운영 그룹 소속을 지우고 그 계정의 `authorization_version`을 올린다.
  3. **로그인·세션:** admin 앱은 `operator_account`만 보고 로그인시킨다(`OperatorAuthenticationService`). 세션 쿠키는 `KHARMINE_ADMIN_SESSION`(경로 `/admin`)으로 서비스의 `KHARMINE_SESSION`과 다르다. 세션에 담는 주체도 `AuthenticatedOperator`로 회원의 `AuthenticatedUser`와 종류가 다르고, admin 앱의 `OperatorStateFilter`는 운영자 주체가 아니면 로그인하지 않은 것으로 처리한다. 실패 문구·요청 제한·세션 회전 규칙은 회원 로그인과 같고, 실패 횟수는 따로 센다.
  4. **세션 표는 공유한다.** Spring Session의 `SPRING_SESSION` 표는 두 앱이 계속 같이 쓴다. 분리는 쿠키 이름·경로와 주체 종류로 한다. 회원 세션 ID를 관리자 쿠키에 넣어도 주체가 회원이라 관리자 페이지에서는 비로그인이다. 운영자 세션을 끊을 때는 `operator_session_activity`에 기록된 세션만 지운다.
  5. **운영자 계정 만들기:** 첫 운영자는 `deploy.sh bootstrap-admin`(core 이미지의 `first-operator` 프로필, `iam:manage`를 가진 활성 운영자가 없을 때만), 로컬은 `.env`의 `BOOTSTRAP_ADMIN_*`(seed) 또는 `scripts/dev/bootstrap-dev-user.sh`. 그다음부터는 `/admin/operators/new`. 만든 직후의 운영자는 어떤 그룹에도 속하지 않아 권한이 없고, 그룹 화면에서 그룹에 넣어야 한다(첫 운영자만 `GROUP_OPERATORS`에 바로 들어간다).
  6. **운영자 비밀번호:** 일회용 링크 `<주소>/admin/password#token=…`(24시간, 한 번)로 운영자가 스스로 정한다. 토큰은 주소 조각(`#`) 뒤에 있어 서버 로그에 남지 않고, 화면의 스크립트가 숨김 필드로 옮긴 뒤 주소에서 지운다. **이 화면은 스크립트가 켜져 있어야 한다**(admin의 다른 화면은 스크립트 없이 동작한다). 회원의 비밀번호 설정(`/password-reset`, ADR 0036)은 그대로다.
  7. **작업자 기록 (V0096):** 운영 작업을 한 사람은 운영자 계정으로 남긴다. `audit_log`·`job_request`에 `actor_operator_id`를 더하고 `actor_type`에 `OPERATOR`를 더했다. `job_operation`·`job_schedule_revision`·`market_data_setting_revision`에 `actor_operator_id`, `market_data_setting`에 `updated_by_operator_id`, `community_report`·`instrument_mapping_issue`에 `resolved_by_operator_id`를 더했다. **예전 기록은 그때의 회원 계정을 가리키는 열(`actor_user_id`, `resolved_by`, `updated_by`)에 그대로 남고**, 새 기록은 운영자 열에 쓴다. 화면은 둘 중 있는 쪽의 이름을 보여 준다.
  8. **마지막 관리자 보호(INV-18):** `iam:manage`를 가진 활성 **운영자**가 0명이 되는 변경을 막는다. 회원의 정지·탈퇴는 이 규칙과 무관해졌다(회원은 운영 권한을 가질 수 없다).
  9. **화면:** 관리자 페이지에 운영자 목록·만들기·상세(`/admin/operators*`: 비밀번호 설정 링크, 정지·해제, 2단계 인증 초기화)를 더했다. 2단계 인증 초기화는 사용자 상세에서 운영자 상세로 옮겼다. 그룹 화면의 멤버는 운영자이고 운영자 이메일로 더한다. "사용자" 화면은 회원 계정만 다룬다.
- **대안:**
  - (가) 같은 표에 계정 종류만 두기 → 변경이 가장 작지만 사용자가 완전 분리를 골랐다. 같은 이메일을 양쪽에 둘 수 없다.
  - (나) 로그인 세션만 분리 → 한 계정이 양쪽을 다 쓰므로 비밀번호 하나가 새면 양쪽이 열린다.
  - (다) 세션 표까지 분리(`spring.session.jdbc.table-name`) → 표·정리 작업이 하나 더 생긴다. 쿠키와 주체 종류로 이미 섞이지 않으므로 하지 않았다.
  - (라) 예전 작업자 기록을 운영자 표로 옮기기 → 기존 관리자를 운영자 표에 복사해야 해서 결정 2와 어긋난다.
- **영향:**
  - **기존 환경을 올리면 관리자 페이지에 로그인할 수 있는 계정이 없어진다.** 마이그레이션 뒤 `deploy.sh bootstrap-admin`(로컬은 seed 또는 `bootstrap-dev-user.sh`)으로 운영자를 새로 만들어야 한다. 2단계 인증도 다시 등록한다.
  - 한쪽에서 로그인해도 다른 쪽은 로그인되지 않는다. 운영자가 서비스를 쓰려면 회원 계정을 따로 만든다.
  - 운영자 세션은 관리자 페이지의 "세션" 화면에 나오지 않는다(그 화면은 회원 세션이다). 운영자 세션은 정지·2단계 인증 초기화·비밀번호 설정 때 모두 끊긴다.
  - 감사 로그의 `actor_type`이 `USER`·`OPERATOR`·`SYSTEM` 셋이 됐다. 운영자 대상의 감사 동작은 `OPERATOR_CREATE`·`OPERATOR_PASSWORD_LINK_ISSUE`·`OPERATOR_SUSPEND`·`OPERATOR_UNSUSPEND`이고 대상 종류는 `OPERATOR`다.
  - 이 ADR이 바꾸는 이전 결정: admin ARCH 2장의 "세션을 core 앱과 공유", admin SPEC A1의 "관리자는 `GROUP_OPERATORS`에도 들어간다", ADR 0018의 2단계 인증 표(`user_mfa*` → `operator_mfa*`), ADR 0036의 최초 관리자(회원 계정이 아니라 운영자 계정을 만든다), ADR 0009의 로컬 관리자 seed(`BOOTSTRAP_ADMIN_*`가 운영자 계정을 만든다). CLAUDE.md 핵심 결정의 어드민 항목도 고쳤다.
- **되돌리기:** 코드는 이 변경의 커밋을 되돌린다. DB는 되돌리는 마이그레이션이 필요하다: 운영자 계정을 `app_user`로 옮기고 `operator_group_member`를 `user_group_member`로 옮긴 뒤 작업자 열을 합쳐야 한다. `user_mfa*`의 등록 정보는 V0095에서 지웠으므로 돌아오지 않는다.
- **관련 요구사항:** admin SPEC A1·A2·A3·A9, INV-17·INV-18, AUTH-03·06, admin ARCH 1·2장, admin WEB 2.1~2.3, AT-123~126, ADR 0009·0018·0036
