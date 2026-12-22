# ADR 0007: 인증 동작의 빈칸 메우기와 잠정 오류 코드 (확인 필요)

- **ID:** ADR-0007 (2026-12-22) — **잠정. jay 확인 필요**
- **배경:** M1을 구현하며 스펙이 정하지 않은 부분이 있었다. 멈추지 않고 아래처럼 정해 구현했고, 확정되면 스펙(REST_API 3장 표 등)에 반영해야 한다. 이 ADR만으로 스펙 문서를 고치지 않았다.
- **선택:**
  1. **이미 가입된 이메일로 가입:** 새 가입과 같은 `201` 응답을 주고 아무것도 만들거나 보내지 않는다(로그인 실패·재발송과 같은 "계정 존재 여부 비노출" 원칙을 가입에도 적용). 가입 응답에는 사용자 ID가 없다. 닉네임 중복은 이메일보다 먼저 검사해 `409 NICKNAME_CONFLICT`로 알린다.
  2. **비밀번호가 맞은 뒤의 상태 안내:** 미확인 계정은 `403 EMAIL_NOT_VERIFIED`, 정지 계정은 `403 ACCOUNT_SUSPENDED`. 비밀번호가 틀리면 상태와 무관하게 `401 INVALID_CREDENTIALS`(같은 문구)다. 탈퇴 처리 중·완료 계정은 `INVALID_CREDENTIALS`.
  3. **만료·사용된·잘못된 토큰:** 확인·재설정 모두 `422 TOKEN_INVALID`. 새 토큰을 발급하면 같은 용도의 이전 토큰은 못 쓴다.
  4. **입력 형식 오류**(이메일 형식, 비밀번호 12~128자, 닉네임 2~20자·보이지 않는 문자): `400 INVALID_REQUEST`(ADR 0005).
  5. **로그인 제한:** 실패만 센다. 계정 해시·IP 각각 15분 창에서 실패 10회에 도달하면 그 뒤 요청은 맞는 비밀번호여도 `429 RATE_LIMITED` + `Retry-After`. 재인증·비밀번호 변경의 현재 비밀번호 확인도 사용자별로 같은 한도를 쓴다.
  6. **메일 링크의 토큰 위치:** `…/verify-email#token=…`, `…/password-reset#token=…`처럼 URL 조각(#)에 둔다. 조각은 서버로 전송되지 않아 접근 로그·프록시 로그에 남지 않는다. 화면은 읽는 즉시 주소에서 지운다.
  7. **비밀번호 변경(`PUT /me/password`):** 다른 세션을 끊지 않는다(스펙은 재설정만 전 세션 폐기를 요구). 끊으려면 "다른 기기 모두 로그아웃"을 쓴다.
  8. **세션 종료 방식:** `SPRING_SESSION` 행을 지운다(api·admin·worker 공통). 그와 별개로 매 요청 계정 상태·절대 만료(12시간)를 확인한다.
  9. **`public_profile.visibility_status` 값:** `VISIBLE`/`HIDDEN`(DB 문서에 값 목록이 없음). 가입 시 `VISIBLE`.
  10. **`audit_log.outcome` 값:** `SUCCESS`/`DENIED`/`FAILED`(admin DB 문서에 값 목록이 없음).
  11. **권한 캐시 없음:** 권한은 매 요청 DB에서 읽는다(요청당 조회 2~3회). 캐시를 넣을 때는 키에 `authorization_version`을 포함한다(admin ARCH 1장).
- **잠정 코드:** `NICKNAME_CONFLICT`(409), `TOKEN_INVALID`(422), `EMAIL_NOT_VERIFIED`(403), `ACCOUNT_SUSPENDED`(403).
- **영향:** `ErrorCode`, `core/web/ErrorMessages`, 인증 유스케이스, 프런트 문구.
- **되돌리기:** 각 항목은 유스케이스 한 곳과 테스트만 바꾸면 된다.
- **관련 요구사항:** SPEC 5장, REST_API 1.10·2.1·3장, AT-01~05·09.
