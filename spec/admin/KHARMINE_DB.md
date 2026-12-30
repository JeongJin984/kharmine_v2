# Kharmine 어드민 DB 테이블 명세서

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 권한·감사 테이블만 다룬다. 공통 규약(타입, `(공통)` 컬럼, UUID, 시간, 문자셋)과 `app_user`(`authorization_version` 포함)·`user_session_activity`·배치 테이블은 `../core/KHARMINE_DB.md`.

---

## 1. 권한 (어드민 SPEC A1·A2)

관계: `app_user ─< user_group_member >─ user_group ─< group_role >─ iam_role ─< role_permission >─ iam_permission`, 운영자는 `operator_account ─< operator_group_member >─ user_group`. 계정에 역할을 직접 붙이는 테이블은 없다. `GROUP_MEMBERS`에는 회원만, 그 밖의 그룹에는 운영자만 속한다(ADR 0039, 유스케이스에서 막는다).

### user_group
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| code | VARCHAR(255) | U, NN | 예: GROUP_MEMBERS, GROUP_OPERATORS |
| name | VARCHAR(255) | NN | |
| description | TEXT | | |
| built_in | boolean | NN | 기본 그룹은 수정·삭제 불가 |

### user_group_member
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| group_id | BINARY(16) | NN, FK→user_group | |
| user_id | BINARY(16) | NN, FK→app_user(코어) | |
| created_at | DATETIME(6) | NN | |
| | | U(group_id, user_id) | |

### operator_account (운영자 계정, V0091, ADR 0039)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| email | VARCHAR(255) | NN | |
| email_normalized | VARCHAR(255) | U, NN | 운영자 안에서만 고유. 같은 값이 `app_user`에 있어도 된다 |
| password_hash | VARCHAR(255) | | NULL이면 비밀번호 설정 전. CK(`ACTIVE`이면 NOT NULL) |
| name | VARCHAR(60) | NN | 화면·감사 로그에 보이는 이름. 고유하지 않다 |
| account_status | VARCHAR(32) | NN, CK(PENDING_VERIFICATION/ACTIVE/SUSPENDED) | `PENDING_VERIFICATION` = 비밀번호 설정 전 |
| authorization_version | integer | NN, 기본 0 | 상태·그룹 소속이 바뀌면 올린다 |
| last_login_at | DATETIME(6) | | |

### operator_group_member (V0092)
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| group_id | BINARY(16) | NN, FK→user_group | `GROUP_MEMBERS`는 넣지 않는다 |
| operator_id | BINARY(16) | NN, FK→operator_account | |
| created_at | DATETIME(6) | NN | |
| | | U(group_id, operator_id) | |

### operator_password_token / operator_session_activity (V0093·V0094)

| 테이블 | 컬럼 | 설명 |
|---|---|---|
| operator_password_token | id BINARY(16) PK, operator_id BINARY(16) FK→operator_account, token_hash VARCHAR(255) U, expires_at DATETIME(6), consumed_at DATETIME(6) NULL, created_at DATETIME(6) | 운영자 비밀번호 설정 링크. 원문은 저장하지 않는다. 24시간·일회용 |
| operator_session_activity | management_id BINARY(16) PK, framework_session_ref VARCHAR(255) U, operator_id BINARY(16) FK→operator_account, authenticated_at, last_seen_at, absolute_expires_at DATETIME(6), masked_ip VARCHAR(255) NULL, user_agent_summary VARCHAR(255) NULL | 운영자 세션 관리 정보. 모양은 코어의 `user_session_activity`와 같다. 실제 세션 행은 `SPRING_SESSION`에 있다 |

### iam_role
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| (공통) | | | |
| code | VARCHAR(255) | U, NN | USER / BATCH_OPERATOR / MODERATOR / ADMIN / 사용자 정의 |
| name | VARCHAR(255) | NN | |
| built_in | boolean | NN | 기본 역할은 UI 수정 금지 |

### iam_permission
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| code | VARCHAR(255) | PK | 예: `portfolio:read:own`. 마이그레이션으로만 등록 |
| description | TEXT | NN | |

### group_role / role_permission
| 테이블 | 컬럼 | 제약 |
|---|---|---|
| group_role | group_id BINARY(16) FK→user_group, role_id BINARY(16) FK→iam_role | U(group_id, role_id) |
| role_permission | role_id BINARY(16) FK→iam_role, permission_code VARCHAR(255) FK→iam_permission | U(role_id, permission_code) |

### iam_guard
| 컬럼 | 타입 | 제약 | 설명 |
|---|---|---|---|
| singleton_key | VARCHAR(255) | PK, CK(='GLOBAL') | 행 1개 |
| version | integer | NN | 마지막 IAM 관리자 판단 시 이 행을 잠근다 |

### operator_mfa / operator_mfa_recovery_code (V0095, ADR 0018·0039)

| 테이블 | 컬럼 | 설명 |
|---|---|---|
| operator_mfa | operator_id BINARY(16) PK FK→operator_account, secret_ciphertext VARBINARY(255), last_used_step BIGINT, enrolled_at DATETIME(6) | 인증 앱 등록. 비밀은 암호문만. last_used_step 이하의 코드는 거부 |
| operator_mfa_recovery_code | operator_id BINARY(16) FK→operator_mfa(CASCADE), code_hash VARCHAR(64), used_at DATETIME(6) NULL, PK(operator_id, code_hash) | 복구 코드의 SHA-256 해시 |

2단계 인증은 운영자 계정에만 있다. 회원 계정에 묶여 있던 `user_mfa`·`user_mfa_recovery_code`는 V0095에서 지웠고 등록 정보는 옮기지 않았다.

## 2. 감사

| 테이블 | 주요 컬럼 | 제약·규칙 |
|---|---|---|
| audit_log | id, occurred_at, actor_type VARCHAR(32) CK(USER/OPERATOR/SYSTEM), actor_user_id BINARY(16) NULL(회원), actor_operator_id BINARY(16) NULL(운영자, V0096), action VARCHAR(255), target_type VARCHAR(255), target_id VARCHAR(255), outcome VARCHAR(32) CK, reason TEXT, request_id VARCHAR(255), trace_id VARCHAR(255), sanitized_before JSON, sanitized_after JSON | append-only(애플리케이션 계정에 UPDATE·DELETE 권한 없음). IX(occurred_at DESC, id DESC). 토큰·비밀번호·계좌번호·원문 금지 |

- 운영 유스케이스의 작업자는 `OPERATOR`이고 `actor_operator_id`에 운영자 ID를 쓴다(ADR 0039). V0096 이전의 운영 기록은 `USER`와 `actor_user_id`(그때의 회원 계정)로 남아 있다. 감사 로그 화면은 둘 중 있는 쪽의 이름을 보여 주고, 작업자 필터는 두 열을 모두 본다.

## 3. 마이그레이션

- **V0097 (ADR 0039):** 회원 계정의 `GROUP_MEMBERS` 밖 그룹 소속을 `user_group_member`에서 지우고 그 계정의 `authorization_version`을 올린다. 운영자 계정은 만들지 않는다(올린 뒤 최초 관리자 명령으로 만든다).

- 권한 코드·기본 역할·기본 그룹은 일반 마이그레이션으로 만들고, 다시 실행해도 중복되지 않게 한다(`built_in=true`).
