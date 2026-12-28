# Kharmine 어드민 DB 테이블 명세서

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 권한·감사 테이블만 다룬다. 공통 규약(타입, `(공통)` 컬럼, UUID, 시간, 문자셋)과 `app_user`(`authorization_version` 포함)·`user_session_activity`·배치 테이블은 `../core/KHARMINE_DB.md`.

---

## 1. 권한 (어드민 SPEC A1·A2)

관계: `app_user ─< user_group_member >─ user_group ─< group_role >─ iam_role ─< role_permission >─ iam_permission`. 사용자에게 역할을 직접 붙이는 테이블은 없다.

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

### user_mfa / user_mfa_recovery_code (ADR 0018)

| 테이블 | 컬럼 | 설명 |
|---|---|---|
| user_mfa | user_id BINARY(16) PK FK→app_user, secret_ciphertext VARBINARY(255), last_used_step BIGINT, enrolled_at DATETIME(6) | 인증 앱 등록. 비밀은 암호문만. last_used_step 이하의 코드는 거부 |
| user_mfa_recovery_code | user_id BINARY(16) FK→user_mfa(CASCADE), code_hash VARCHAR(64), used_at DATETIME(6) NULL, PK(user_id, code_hash) | 복구 코드의 SHA-256 해시 |

탈퇴하면 함께 지운다.

## 2. 감사

| 테이블 | 주요 컬럼 | 제약·규칙 |
|---|---|---|
| audit_log | id, occurred_at, actor_type VARCHAR(32) CK(USER/SYSTEM), actor_user_id BINARY(16) NULL, action VARCHAR(255), target_type VARCHAR(255), target_id VARCHAR(255), outcome VARCHAR(32) CK, reason TEXT, request_id VARCHAR(255), trace_id VARCHAR(255), sanitized_before JSON, sanitized_after JSON | append-only(애플리케이션 계정에 UPDATE·DELETE 권한 없음). IX(occurred_at DESC, id DESC). 토큰·비밀번호·계좌번호·원문 금지 |

## 3. 마이그레이션

- 권한 코드·기본 역할·기본 그룹은 일반 마이그레이션으로 만들고, 다시 실행해도 중복되지 않게 한다(`built_in=true`).
