# 운영 Runbook (Admin, M5)

admin SPEC A9의 절차. 화면 경로는 Admin(`/admin/**`) 기준이고, 모든 변경은 사유가 필수이며 감사 로그(`/admin/audit-logs`)에 남는다.
화면에 시세 키·토큰·사용자 금액은 나오지 않는다. 비상 SQL은 앱으로 처리할 수 없을 때만 쓰고, 실행 전후를 작업 기록에 남긴다.

## 1. 최초 관리자

- **로컬:** `.env`의 `BOOTSTRAP_ADMIN_EMAIL`·`BOOTSTRAP_ADMIN_NICKNAME`·`BOOTSTRAP_ADMIN_PASSWORD`를 채우고 `./scripts/run.sh up`(seed 단계가 만든다), 또는 `./scripts/bootstrap-dev-user.sh`(대화형). README "관리자 계정" 참고.
- **운영:** 첫 사용자가 사용자 앱에서 가입·이메일 확인을 마친 뒤, 운영 DB에서 일회성으로 관리자 그룹에 넣는다. 작업 기록 필수.

  ```sql
  -- 운영 DB, 마이그레이션 계정. :email은 가입한 운영자 이메일(정규화된 소문자).
  START TRANSACTION;
  INSERT INTO user_group_member (group_id, user_id, created_at)
  SELECT g.id, u.id, UTC_TIMESTAMP(6) FROM user_group g, app_user u
  WHERE g.code = 'GROUP_OPERATORS' AND u.email_normalized = :email AND u.account_status = 'ACTIVE';
  UPDATE app_user SET authorization_version = authorization_version + 1 WHERE email_normalized = :email;
  INSERT INTO audit_log (id, occurred_at, actor_type, action, target_type, target_id, outcome, reason)
  SELECT UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), 'SYSTEM', 'IAM_BOOTSTRAP_ADMIN', 'USER', BIN_TO_UUID(id), 'SUCCESS',
         '최초 관리자 지정(작업 기록 번호 기재)'
  FROM app_user WHERE email_normalized = :email;
  COMMIT;
  ```

## 2. 관리자 권한 오부여 회수

1. `/admin/groups` → 그 사용자가 든 그룹(보통 `GROUP_OPERATORS` 또는 사용자 정의 운영 그룹) → **멤버**에서 체크를 풀고 사유를 적어 저장(재인증).
2. 다음 요청부터 바로 막힌다(`authorization_version`). 세션을 끊어야 하면 `/admin/users/{id}`의 세션 표에서 **종료**.
3. 역할 자체가 잘못됐으면 `/admin/roles/{id}`에서 권한 체크박스를 고친다. 기본 역할은 바꿀 수 없다.
4. 마지막 관리자를 빼는 변경은 `LAST_IAM_ADMIN_REQUIRED`로 거부된다. 다른 관리자를 먼저 넣는다.

## 3. 마지막 관리자 복구 (앱으로 불가능할 때만)

`iam:manage`를 가진 활성 사용자가 없어 Admin으로 IAM을 고칠 수 없을 때(예: DB 직접 수정 사고). 앱은 0명이 되는 변경을 막으므로 정상 운영에서는 생기지 않는다.

```sql
-- 비상 절차. 운영 DB, 마이그레이션 계정. 작업 기록 필수.
START TRANSACTION;
SELECT version FROM iam_guard WHERE singleton_key = 'GLOBAL' FOR UPDATE;
-- 정지돼 있으면 먼저 활성으로(정지 사유를 확인한 뒤에만).
UPDATE app_user SET account_status = 'ACTIVE' WHERE email_normalized = :email AND account_status = 'SUSPENDED';
INSERT IGNORE INTO user_group_member (group_id, user_id, created_at)
SELECT g.id, u.id, UTC_TIMESTAMP(6) FROM user_group g, app_user u
WHERE g.code = 'GROUP_OPERATORS' AND u.email_normalized = :email;
UPDATE app_user SET authorization_version = authorization_version + 1 WHERE email_normalized = :email;
INSERT INTO audit_log (id, occurred_at, actor_type, action, target_type, target_id, outcome, reason)
SELECT UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), 'SYSTEM', 'IAM_EMERGENCY_RECOVERY', 'USER', BIN_TO_UUID(id), 'SUCCESS',
       '마지막 관리자 비상 복구(작업 기록 번호 기재)'
FROM app_user WHERE email_normalized = :email;
COMMIT;
```

## 4. 매일 배치 실패·부분 실패 확인

1. `/admin` 현황의 **실패·부분 실패 작업**(최근 24시간) 카드 → `/admin/jobs?status=FAILED` 또는 `PARTIAL_FAILED`.
2. 작업 상세에서 대상(task)별 결과·오류 코드·시도·Batch 실행 ID를 본다. 단계별 건수는 Spring Batch 실행 기록에서 읽은 값이다.
3. 아래 5장의 기준으로 **재시작** 또는 **새 수동 갱신**을 고른다.

## 5. 실패 재시작 vs 새 수동 갱신

| 상황 | 할 일 |
|---|---|
| 대상 묶음 전체가 실패(`FAILED`): 제공자 장애·시간 초과·키 만료(원인 해결 뒤) | 작업 상세 → **재시작**. 실패·중단 대상만 같은 실행 인스턴스에 새 실행으로 돈다. 성공한 묶음은 다시 돌지 않는다(AT-44). |
| 일부 종목만 실패(`PARTIAL_FAILED` 대상) | 그 대상은 재시작되지 않는다(배치는 정상 종료). `/admin/market-data/stale`에서 종목을 확인하고, `/admin/jobs/new` → 시세 갱신 **종목 지정**으로 새 수동 갱신. |
| 중지했던 작업(`STOPPED`) | 원인을 정리한 뒤 **재시작**. |
| `RECOVERY_REQUIRED` | 7장. |
| 화면 갱신(PRICE_REFRESH, 가벼운 작업) | 재시작하지 않는다. 사용자가 다시 갱신하거나 매일 23:59 갱신이 채운다. |

재시작한 뒤의 시도 횟수는 재시작 시점부터 다시 센다(요청에 고정된 최대 시도 횟수, 기본 3).

## 6. 시세 키 만료·로테이션

- **증상:** 현황(`/admin`, `/admin/market-data`)에 **시세 키 인증 실패** 알림, 작업 오류 코드 `PROVIDER_AUTH_FAILED`. 키 인증 실패는 재시도하지 않고 바로 실패한다.
- **조치:**
  1. 비밀 저장소에서 `MARKET_DATA_APP_KEY_REF`·`MARKET_DATA_APP_SECRET_REF`가 가리키는 값을 새 키로 바꾼다. 키를 DB·화면·로그·채팅에 붙여 넣지 않는다.
  2. worker를 재시작한다(로컬: `docker compose restart worker`, 운영: 배포 도구로 worker 롤링 재시작). api·admin은 키를 쓰지 않는다.
  3. 실패한 시세 작업을 **재시작**한다(5장).
- P0(MOCK)에는 실제 키가 없다. 로컬에서 증상을 재현하려면 테스트의 `AUTH_EXPIRED` 시나리오를 쓴다(local/test 전용).

## 7. RECOVERY_REQUIRED 복구

- **뜻:** 같은 대상이 최대 시도 횟수만큼 시작됐는데 끝나지 못했다(대개 worker가 실행 중에 반복해서 죽음). 자동으로 더 돌리지 않는다.
- **조치:**
  1. worker 로그에서 그 시각의 오류(예외 종류만 남는다)와 재시작·OOM 기록을 본다.
  2. 원인을 고친 뒤 작업 상세 → **재시작**. 죽은 실행이 STARTED로 남아 있으면 worker가 `JobOperator.recover`로 정리한 뒤 다시 시작한다.
  3. `BATCH_*` 메타데이터를 SQL로 고치지 않는다(재시작이 새 인스턴스가 되거나 이력이 깨진다).

## 8. 종목 매핑 실패 처리

1. `/admin/market-data/unmapped`: 제공자가 모른다고 한 종목(가격 갱신 때 자동 격리)과 보유 중인데 제공자 코드가 없는 종목이 보인다.
2. 제공자 문서·종목 마스터에서 정확한 코드를 확인한다. **이름이 비슷하다는 이유로 연결하지 않는다.** 후보 칸은 참고용이다.
3. **연결**(코드 입력) 또는 **지원 안 함**(재인증·사유). 지원 안 함 종목은 평가에서 그 종목만 빠진다(가격 누락과 구분).
4. 다른 종목에 이미 연결된 코드는 쓸 수 없다. 그 종목의 연결을 먼저 바로잡는다.
5. 연결한 뒤 그 종목으로 수동 시세 갱신을 돌려 가격이 들어오는지 확인한다.

## 9. dry-run 검증 후 실제 반영

1. `/admin/jobs/new`에서 같은 조건으로 **검증 전용으로 실행**. 가격·평가·라벨·후속 요청은 바뀌지 않고 건수만 남는다(시세 검증 전용도 제공자는 부르므로 호출 한도를 쓴다).
2. 상세에서 대상·성공·실패 건수와 오류 코드를 확인한다.
3. 문제가 없으면 같은 조건으로 **실제 반영 실행**(확인 대화상자). 같은 유형이 대기·실행 중이면 `JOB_ALREADY_RUNNING`으로 거부되므로 앞 작업이 끝난 뒤 낸다.

## 10. 잘못된 공개 라벨 일괄 숨김

- 라벨은 응답 시점마다 동의·만료·정지·원장 변경을 다시 검사하므로, 계정 정지(`/admin/users/{id}`)만으로도 그 사용자의 라벨은 바로 숨겨진다.
- 계산이 잘못된 경우: `/admin/jobs/new` → **라벨 재생성**(사용자 ID 목록)으로 다시 계산한다.
- 범위가 넓고 급하면(비상): 라벨 스냅샷은 파생 데이터이므로 지운 뒤 재생성할 수 있다. 지우는 동안 라벨은 보이지 않는다(틀린 라벨보다 잠깐 없는 쪽).

  ```sql
  -- 비상 절차. 작업 기록 필수. 지운 뒤 Admin에서 라벨 재생성을 요청한다.
  DELETE FROM badge_snapshot WHERE user_id IN (:userIds);
  ```

## 11. 작업 중지·취소

- **중지:** 실행 중인 배치를 협력적으로 멈춘다. 아직 시작하지 않은 대상은 바로 STOPPED, 실행 중인 대상은 다음 확인 지점(받은 가격을 반영하기 직전)에서 멈춘다. 이미 반영된 결과는 되돌리지 않는다.
- **취소:** 시작 전 요청만. 하나라도 시작했으면 중지를 쓴다.
- worker가 죽으면 임대(120초)가 끝난 뒤 다른 worker가 이어받는다(AT-42). 같은 전체 시세 갱신이 두 worker에서 동시에 돌지 않는다(업무 잠금, AT-38).

## 12. 관찰 지표 (현재 제공 범위)

`/admin/market-data`와 `/admin` 현황에서 DB로부터 계산해 보여 준다.

| 지표 | 화면 |
|---|---|
| 오늘 시세 대상·성공·실패·건너뜀(캐시·대기) 수, 화면 갱신 요청 수 | 시세 현황 |
| 대기열 길이, 가장 오래 기다린 작업 시각(queue_oldest_age) | 시세 현황 |
| 최근 24시간 오류 코드별 건수(제공자 오류·한도 초과·임대 상실) | 시세 현황 |
| 지연·누락 종목 수, 매핑 실패 종목 수 | 시세 현황·현황 카드 |
| 최근 24시간 실패·부분 실패 작업 수, 진행 중 작업 수 | 현황 카드 |
| 48시간이 지난 누락 회차 | 시세 현황 |

ARCH 7장의 Prometheus형 지표 내보내기(`job_request_total` 등)는 아직 없다(진행표 참고).
