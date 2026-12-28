# ADR 0005: 잠정 오류 코드 INVALID_REQUEST·INTERNAL_ERROR (확인 필요)

- **ID:** ADR-0005 (2026-12-22) — **잠정. jay 확인 필요**
- **배경:** REST_API 1.6은 400(본문·쿼리 스키마 위반)을 정의하지만 3장 오류 코드 표에는 400과 일반 500에 쓸 코드가 없다. 모든 오류를 같은 봉투로 돌려주려면 코드가 필요하다.
- **대안:** (a) 잠정 코드 두 개 추가 (b) 코드 없이 상태 코드만.
- **선택:** (a) `INVALID_REQUEST`(4xx 중 표에 없는 프레임워크 오류: 400·405·415 등, 상태 코드는 원래 값 유지), `INTERNAL_ERROR`(500). 표에 있는 코드(`AUTHENTICATION_REQUIRED`, `FORBIDDEN`, `CSRF_INVALID`, `RESOURCE_NOT_FOUND`, `PROVIDER_NOT_IMPLEMENTED`)는 표대로 쓴다.
- **영향:** `ErrorCode`, `GlobalExceptionHandler`. 확정되면 REST_API 3장 표에 추가해야 한다(이 ADR만으로 스펙을 고치지 않았다).
- **되돌리기:** enum 값 이름만 바꾸면 된다. 아직 이 코드에 의존하는 클라이언트가 없다.
- **관련 요구사항:** REST_API 1.5·1.6·3장.
