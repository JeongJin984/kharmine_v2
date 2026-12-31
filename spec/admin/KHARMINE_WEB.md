# Kharmine Admin 화면·폼 라우트 (Thymeleaf)

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 Admin 화면의 GET 페이지와 폼 POST 라우트를 다룬다. Admin은 Thymeleaf 서버 렌더링이라 JSON Admin API가 없다(jay, 2026-12-21). 구현 방식(보안 필터, PRG, 제출 토큰, version 필드)은 같은 폴더 `KHARMINE_CODE_ARCHITECTURE.md` 2장, 제품 규칙은 같은 폴더 `KHARMINE_SPEC.md`.

---

## 1. 공통

- 모든 경로는 `/admin` 아래, `admin:access` + 표의 권한. 권한이 없으면 403 오류 화면, 로그인 안 했으면 `/admin/login`으로. Admin은 별도 실행 앱(어드민 아키텍처 2장).
- 변경은 모두 **폼 POST**이고 처리 후 리다이렉트(PRG) + 결과 flash 메시지. 모든 폼에 CSRF 숨김 필드와 일회용 제출 토큰. 한 번만 보여 주는 비밀(MFA 복구 코드, 비밀번호 설정 링크)은 예외로 POST 응답에서 바로 그린다. 리다이렉트하면 세션 저장소에 평문으로 남기 때문이다. 그 화면은 캐시하지 않고, 새로 고치면 다시 나오지 않는다.
- 표의 표시: `R` = 최근 5분 재인증 필요(없으면 재인증 화면으로 보낸 뒤 복귀), `V` = `version` 숨김 필드로 충돌 검사, 사유 = `reason` 입력 필수.
- 타인 금융정보를 보여 주는 화면은 없다. 세션 비밀값·비밀번호 해시는 화면에 나오지 않는다.

## 2. 라우트

### 2.1 현황

| 메서드 | 경로 | 권한 | 설명 |
|---|---|---|---|
| GET | `/admin/login` | 없음 | 운영자 로그인 폼. 운영자 계정으로만 로그인한다(회원 계정은 안 된다, ADR 0039). 실패 문구·요청 제한은 코어와 같은 규칙 |
| POST | `/admin/login` | 없음 | 로그인 후 `/admin`으로. 세션 쿠키는 `KHARMINE_ADMIN_SESSION`(경로 `/admin`)이고 서비스 세션과 따로다 |
| POST | `/admin/logout` | 로그인 | 로그아웃(운영자 세션만 끝난다. 서비스 로그인과 무관) |
| GET | `/admin/password` | 없음 | 운영자 비밀번호 설정 폼. 일회용 링크(`/admin/password#token=…`)로 연다. 스크립트가 토큰을 숨김 필드로 옮긴다(스크립트 필요) |
| POST | `/admin/password` | 없음 | 토큰·새 비밀번호·확인을 받아 비밀번호를 정하고 `/admin/login`으로. 토큰이 만료·사용됐으면 `TOKEN_INVALID`, 비밀번호 규칙 위반·불일치는 폼을 다시 보여 준다(422) |
| GET | `/admin` | admin:access | 운영 현황(보유 권한별 카드만) |
| GET | `/admin/reauthenticate?returnTo=…` | admin:access | 비밀번호 재확인 폼(`returnTo`는 `/admin/` 아래 상대 경로만) |
| POST | `/admin/reauthenticate` | admin:access | 재인증 후 `returnTo`로 리다이렉트(5분 유효) |
| GET | `/admin/mfa` | admin:access | MFA 코드 입력 폼. 이미 확인했으면 남은 복구 코드 수와 다시 등록 링크. MFA가 꺼져 있으면 404 |
| POST | `/admin/mfa` | admin:access | 6자리 코드 또는 복구 코드 확인 |
| GET | `/admin/mfa/setup` | admin:access, R | 등록 폼(QR 코드·직접 입력 키). 등록된 사용자는 코드를 확인한 세션만 |
| POST | `/admin/mfa/setup` | admin:access, R | 등록하고 복구 코드를 한 번 보여 준다(PRG 예외, ADR 0018) |
| POST | `/admin/operators/{operatorId}/mfa-reset` | iam:manage, R, 사유 | 다른 운영자의 MFA 초기화, 그 운영자의 세션 종료(본인 것은 불가) |

### 2.2 그룹·역할·권한

| 메서드 | 경로 | 권한·조건 | 설명 |
|---|---|---|---|
| GET | `/admin/groups` | iam:manage | 그룹 목록 |
| GET | `/admin/groups/new` | iam:manage | 그룹 생성 폼 |
| POST | `/admin/groups` | iam:manage, R, 사유 | 그룹 생성 |
| GET | `/admin/groups/{groupId}` | iam:manage | 그룹 상세·수정 폼(역할·멤버 포함) |
| POST | `/admin/groups/{groupId}` | iam:manage, R, V, 사유 | 이름·설명 변경 |
| POST | `/admin/groups/{groupId}/roles` | iam:manage, R, V, 사유 | 그룹 역할 일괄 교체 |
| POST | `/admin/groups/{groupId}/members` | iam:manage, R, V, 사유 | 그룹 멤버(운영자) 일괄 교체. 더할 운영자는 이메일 전체로 적는다. 회원 그룹(`GROUP_MEMBERS`)은 바꿀 수 없다 |
| POST | `/admin/groups/{groupId}/delete` | iam:manage, R, V, 사유 | 삭제(연결된 사용자·기본 그룹이면 오류) |
| GET | `/admin/roles` | iam:manage | 역할 목록 |
| GET | `/admin/roles/new` | iam:manage | 사용자 정의 역할 생성 폼 |
| POST | `/admin/roles` | iam:manage, R, 사유 | 역할 생성 |
| GET | `/admin/roles/{roleId}` | iam:manage | 역할 상세(기본 역할은 읽기 전용) |
| POST | `/admin/roles/{roleId}` | iam:manage, R, V, 사유 | 수정 |
| POST | `/admin/roles/{roleId}/permissions` | iam:manage, R, V, 사유 | 역할 권한 일괄 교체(작업자에게 없는 권한은 거부) |
| POST | `/admin/roles/{roleId}/delete` | iam:manage, R, V, 사유 | 삭제(참조 중이면 오류) |

- 권한 목록은 역할 화면 안의 읽기 전용 체크박스로만 보여 준다(별도 편집 화면 없음).
- 마지막 활성 `iam:manage` 운영자를 없애는 변경은 `LAST_IAM_ADMIN_REQUIRED` 오류로 거부.

**운영자 계정 (ADR 0039)**

| 메서드 | 경로 | 권한·조건 | 설명 |
|---|---|---|---|
| GET | `/admin/operators` | iam:manage | 운영자 목록(이름·이메일·상태·그룹·MFA 등록 여부·마지막 로그인) |
| GET | `/admin/operators/new` | iam:manage | 운영자 계정 생성 폼(이메일·이름·사유). 비밀번호 입력란은 없다 |
| POST | `/admin/operators` | iam:manage, R, 사유 | 운영자 계정을 만들고 일회용 비밀번호 설정 링크를 한 번 보여 준다(PRG 예외). 그룹에는 넣지 않는다. 이메일이 이미 운영자로 있으면 오류 |
| GET | `/admin/operators/{operatorId}` | iam:manage | 기본 정보·그룹·권한·MFA 등록 여부 |
| POST | `/admin/operators/{operatorId}/password-link` | iam:manage, R, 사유 | 새 비밀번호 설정 링크를 한 번 보여 준다(PRG 예외). 비밀번호 설정 전·활성 계정만 |
| POST | `/admin/operators/{operatorId}/suspend` | iam:manage, R, 사유 | 정지(확인 대화상자), 세션 종료. 본인·마지막 관리자는 오류 |
| POST | `/admin/operators/{operatorId}/unsuspend` | iam:manage, R, 사유 | 정지 해제 |

- 메뉴: 권한 ▾ 아래에 운영자 · 그룹 · 역할.

### 2.3 유저·세션

| 메서드 | 경로 | 권한·조건 | 설명 |
|---|---|---|---|
| GET | `/admin/users` | user:read | 회원 계정의 마스킹 목록. 필터 상태·그룹·검색어, 서버 페이지네이션 |
| GET | `/admin/users/new` | iam:manage | 계정 생성 폼(이메일·닉네임·사유). 비밀번호 입력란은 없다 |
| POST | `/admin/users` | iam:manage, R, 사유 | 계정을 만들고 일회용 비밀번호 설정 링크를 한 번 보여 준다(PRG 예외, ADR 0036). 이메일·닉네임이 이미 있으면 오류 |
| GET | `/admin/users/{userId}` | user:read | 기본 정보·그룹·세션 요약(금융정보 없음) |
| POST | `/admin/users/{userId}/password-link` | iam:manage, R, 사유 | 새 비밀번호 설정 링크를 한 번 보여 준다(PRG 예외). 앞서 발급한 링크는 못 쓴다. 비밀번호 설정 전·활성 계정만 |
| POST | `/admin/users/{userId}/suspend` | user:suspend, R, 사유 | 회원 정지(확인 대화상자) |
| POST | `/admin/users/{userId}/unsuspend` | user:suspend, R, 사유 | 정지 해제 |
| POST | `/admin/users/{userId}/community-restriction` | community:moderate, 사유 | 커뮤니티 제한 설정(종료 일시) |
| POST | `/admin/users/{userId}/community-restriction/clear` | community:moderate, 사유 | 커뮤니티 제한 해제 |
| GET | `/admin/sessions` | session:read:any | 회원의 활성 세션(운영자 세션은 나오지 않는다. `?online=true`는 최근 5분 활동) |
| POST | `/admin/sessions/{sessionManagementId}/revoke` | session:revoke:any, 사유 | 세션 종료 |

### 2.4 커뮤니티 운영

| 메서드 | 경로 | 권한·조건 | 설명 |
|---|---|---|---|
| GET | `/admin/community-reports` | community:moderate | 신고 목록(상태 필터) |
| GET | `/admin/community-reports/{reportId}` | community:moderate | 신고 상세·대상 콘텐츠 |
| POST | `/admin/community-reports/{reportId}/resolve` | community:moderate, 사유 | 처리 |
| POST | `/admin/community-reports/{reportId}/dismiss` | community:moderate, 사유 | 기각 |
| POST | `/admin/posts/{postId}/hide` · `/restore` | community:moderate, 사유 | 글 숨김·복구(내용은 못 바꿈) |
| POST | `/admin/comments/{commentId}/hide` · `/restore` | community:moderate, 사유 | 댓글 숨김·복구 |
| GET | `/admin/shared-reports` | community:moderate | 공개 리포트 목록(`status=SHARED`·`HIDDEN`, `q`는 제목 일부 또는 닉네임) |
| GET | `/admin/shared-reports/{reportId}` | community:moderate | 공개 중이거나 숨긴 리포트의 제목·요약(본문 없음). 비공개는 404 |
| POST | `/admin/shared-reports/{reportId}/hide` · `/restore` | community:moderate, 사유 | 공개 리포트 숨김·풀기 |

- 작성자가 삭제한 글·댓글은 복구할 수 없다(오류).

### 2.5 감사

| 메서드 | 경로 | 권한 | 설명 |
|---|---|---|---|
| GET | `/admin/audit-logs` | audit:read | 필터 동작·작업자·대상 유형·대상 ID·기간, 다음 페이지는 keyset 커서 |

### 2.6 배치 운영

| 메서드 | 경로 | 권한·조건 | 설명 |
|---|---|---|---|
| GET | `/admin/jobs` | batch:read | 작업 목록(유형·상태·기간·요청자 필터, PRICE_REFRESH는 기본 숨김) |
| GET | `/admin/jobs/new` | batch:run | 수동 실행 폼(대상 미리보기: 종목 수·포트폴리오 수) |
| POST | `/admin/jobs` | batch:run, R, 사유 | 수동 작업 접수 → 상세 화면으로 리다이렉트 |
| GET | `/admin/jobs/{jobRequestId}` | batch:read | 요청 상세·파라미터·집계·대상별 task·execution·재시작/중지/취소 이력 |
| POST | `/admin/jobs/{jobRequestId}/restart` | batch:run, 사유 | 실패·중단 task만 새 execution |
| POST | `/admin/jobs/{jobRequestId}/stop` | batch:run, 사유 | 실행 중 협력적 중지(되돌리지 않음) |
| POST | `/admin/jobs/{jobRequestId}/cancel` | batch:run, 사유 | 시작 전 요청만 취소 |
| GET | `/admin/schedules` | batch:read | 스케줄 목록 |
| GET | `/admin/schedules/{scheduleId}` | batch:read | 상세·변경 이력(`batch:configure`가 있으면 수정 폼) |
| POST | `/admin/schedules/{scheduleId}` | batch:configure, R, V, 사유 | 사용 여부·시각·기본값 변경 |

**수동 실행 폼 항목:** 작업 유형(PRICE_SYNC / INSTRUMENT_SYNC / DAILY_CLOSE_SYNC(일별 종가, 대상 지정 없음, M9) / PORTFOLIO_RECALCULATE / BADGE_REBUILD), 대상(시세: 전체 또는 종목 1~500개 / 재계산: 포트폴리오 ID / 라벨: 사용자 ID), 재계산 대상 스냅샷 또는 현재 평가, 검증 전용(dry-run) 체크박스, 사유.
- 작업 유형에 맞는 항목만 받는다. 대상이 없으면 `NO_ELIGIBLE_TARGETS`, 형식이 틀리면 입력 오류로 폼을 다시 보여 준다.
- 현재 상태에서 불가능한 재시작·중지·취소는 `INVALID_JOB_STATE`.
- dry-run 제출 버튼은 실제 반영 버튼과 색·문구를 다르게 한다.

### 2.7 시세 현황

| 메서드 | 경로 | 권한·조건 | 설명 |
|---|---|---|---|
| GET | `/admin/market-data` | batch:read | 제공자·모드·마지막 성공/실패·오늘 성공/실패 수 |
| GET | `/admin/market-data/stale` | batch:read | STALE 종목 목록(가격 기준시각·실패 사유) |
| GET | `/admin/market-data/unmapped` | batch:read | 매핑 안 된·모호한 종목 목록 |
| POST | `/admin/market-data/mappings` | batch:configure, R, 사유 | 종목 ↔ 제공자 코드 수동 매핑 또는 "지원 안 함" 표시(`instrument_mapping_issue`, 코어 DB 4장) |

- 키·토큰은 어떤 화면에도 나오지 않는다.

## 3. 오류 표시

오류는 폼을 다시 보여 주거나 flash 메시지로 알리고, 메시지와 함께 오류 코드를 작게 표시한다. 코드는 코어 REST 문서 3장과 같다.

| 코드 | 화면 처리 |
|---|---|
| `FORBIDDEN` | 403 오류 화면 |
| `REAUTHENTICATION_REQUIRED` | 재인증 화면으로 이동 후 복귀 |
| `CSRF_INVALID` | 폼 다시 열기 안내 |
| `VERSION_CONFLICT` | "다른 사람이 먼저 바꿨습니다" + 최신 값으로 폼 다시 표시 |
| `LAST_IAM_ADMIN_REQUIRED` | Admin 전용. 마지막 IAM 관리자 제거 시도 |
| `INVALID_JOB_STATE` | Admin 전용. 현재 작업 상태에서 불가능한 동작 |
| `JOB_ALREADY_RUNNING`, `NO_ELIGIBLE_TARGETS` | 수동 실행 폼 오류 |
| 중복 제출 | 이미 처리된 제출 토큰이면 처리 결과 화면으로 이동(두 번 실행하지 않음) |
