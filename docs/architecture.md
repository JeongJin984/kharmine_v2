# 아키텍처 요약 (P0, M6 시점)

기준은 `spec/core/KHARMINE_CODE_ARCHITECTURE.md`다. 이 문서는 실제 저장소에 무엇이 있는지만 적는다.

```text
Browser ─▶ web(nginx) ─┬─ /            정적 파일 (frontend)
                       ├─ /api/v1/*    api   (backend/core,  :8080) ─┐
                       └─ /admin/*     admin (backend/admin, :8081) ─┼─▶ MySQL 9.7
                                       worker(backend/worker, 포트 없음) ─┘
migrate = core 이미지를 migrate 프로필로 실행 → Flyway 적용 후 종료
```

## 모듈

| 모듈 | 내용 |
|---|---|
| `backend/common` | 라이브러리. `domain`(순수 규칙) ← `application` ← `persistence`·`integrations`. Flyway 마이그레이션, 공용 설정 `kharmine-common.yml` |
| `backend/core` | api 프로세스. 사용자 REST API, 응답 봉투, 요청 ID, 오류 처리, 인증 경계. 계약은 `docs/openapi.yaml` |
| `backend/admin` | admin 프로세스. `/admin/**` 화면(Thymeleaf) |
| `backend/worker` | worker 프로세스. 큐 처리(화면 갱신·재계산), Spring Batch(JDBC JobRepository), 스케줄 |

의존 방향은 `core|admin|worker → common`뿐이다. Gradle `verifyModuleDependencies`와 ArchUnit `ArchitectureTest`가 `check`에서 검사한다.

## 정해 둔 경계

- **숫자:** `DecimalPolicy`(중간 나눗셈 18자리 HALF_EVEN, 저장 시 컬럼 scale). `domain`에 float/double 필드 금지(ArchUnit).
- **시간:** `Clock` 빈 주입. JVM 기본 시간대가 UTC가 아니면 시작 실패(`UtcTimeZoneGuard`). JDBC `connectionTimeZone=UTC`.
- **오류:** `{ error: { code, message, details }, meta: { requestId } }`. 프레임워크 메시지·스택트레이스는 내보내지 않는다.
- **인증:** api·admin 모두 기본 거부, CSRF 유지, 기본 사용자·임시 비밀번호 없음. 공개 가입과 메일 발송은 없다. 계정은 admin 화면에서 만들고, 화면에 한 번 보이는 일회용 링크로 사용자가 비밀번호를 정한다(ADR 0036). 비밀번호 계산은 프로세스당 동시에 2개, DB 트랜잭션 밖(ADR 0016-4).
- **DB 계정:** 마이그레이션 계정(DDL)과 런타임 계정(SELECT/INSERT/UPDATE/DELETE)을 나눈다. 앱은 `ddl-auto=validate`, 시작 시 Flyway를 돌리지 않는다.
- **시세:** `MarketDataAdapter` 하나로만 받는다. 구현은 MOCK뿐이고 실제 제공자는 M7.

## M3에서 더한 것 (포트폴리오·리포트)

- **평가:** `domain/portfolio/PortfolioValuation`이 순수 함수로 현재 비중·이탈(%p)·허용 판정을 낸다. `PortfolioEvaluator`가 저장된 배정·원장·계획·가격만 읽어 입력을 고정하고, worker가 그 결과를 불변 스냅샷으로 저장한다. 포인터는 더 새 입력일 때만 옮긴다. 요청 스레드는 제공자를 부르지 않는다.
- **재계산 요청:** 평가 입력을 바꾸는 유스케이스(거래, 배정, 계획 발행, 계좌 보관·삭제)가 같은 트랜잭션에서 `PORTFOLIO_RECALCULATE` 작업을 큐에 넣는다. 시세 갱신 뒤에는 worker가 넣는다.
- **리포트 본문:** 발행본은 S3(`integrations/storage`), 초안·메타·목차·태그는 MySQL. 발행은 PENDING 커밋 → 업로드 → 한 트랜잭션(버전/리비전 생성 + ATTACHED) 순서다. 읽을 때 SHA-256을 다시 확인한다. 저장소 설정은 api·worker·seed만 받는다.
- **잠금 순서:** 계좌 → 포트폴리오(ID 순) → 슬롯(ID 순) → 리포트.
- **Markdown:** 화면은 `shared/markdown/SafeMarkdown` 하나로만 그린다(원시 HTML 해석 없음 + 허용 목록). 제목 id는 서버와 같은 규칙의 `sec-N`.

자세한 결정은 ADR 0011.

## M4에서 더한 것 (커뮤니티·라벨)

- **가명성:** 커뮤니티 응답의 작성자는 `public_profile`의 ID와 닉네임뿐이다. 내부 사용자 ID는 서버 안에서만 본인 여부·차단·라벨 판정에 쓴다.
- **라벨:** `domain/community/BadgeRules`가 자격(보유 중, 고비중 20%)과 응답 시점 검사를 순수 함수로 정한다. `BadgeService`가 저장된 보유·가격으로 계산해 `badge_snapshot`에 두고, 보여 줄 때마다 동의 버전·숨김·만료·원장 변경·계정 상태를 다시 본다. 비중·금액·수량은 저장하지도 내보내지도 않는다.
- **다시 계산:** 거래, 계좌 보관·해제·삭제, 시세 갱신 뒤에 `BADGE_REBUILD` 작업을 큐에 넣고 worker가 처리한다(공개를 켠 사용자만).
- **쓰기 제한:** 커뮤니티 제한(`community_restricted_until`)은 글·댓글 쓰기·수정만 막고, 횟수 제한은 api 프로세스 메모리에 둔다.

자세한 결정은 ADR 0012.

## M6에서 더한 것 (운영 준비)

- **시작 검사:** `ProductionReadinessGuard`가 `APP_ENV`(local·test·stage·prod)를 요구하고, `prod`에서 준비되지 않은 항목이 있으면 어느 앱도 뜨지 않는다. `stage`(스테이징, ADR 0037)는 비밀값 규칙이 운영과 같고 https·출시 게이트만 요구하지 않는다.
- **탈퇴:** 요청 즉시 로그아웃하고 `ACCOUNT_DELETION` 배치가 금융 기록을 한 트랜잭션으로 지운다. 사용자 행의 뼈대만 남는다.
- **정리:** `HOUSEKEEPING`이 매일 보유를 원장과 맞추고 오래된 작업·토큰·세션 기록을 지운다.
- **지표:** `METRICS_PORT`에서만 Prometheus 형식으로 낸다. DB에서 읽는 지표는 worker만 낸다.

자세한 결정은 ADR 0015·0016, 위협과 대응은 `docs/threat-model.md`, 쿼리는 `docs/query-plans.md`.

## 운영자 계정 분리 (2026-12-30, ADR 0039)

- **계정이 둘이다:** 서비스에 로그인하는 회원 계정(`app_user`)과 관리자 페이지에 로그인하는 운영자 계정(`operator_account`)은 테이블·로그인 유스케이스·세션 쿠키·2단계 인증·비밀번호 설정 토큰이 따로다. 같은 이메일이 양쪽에 있어도 별개다.
- **세션:** api는 쿠키 `KHARMINE_SESSION`(경로 `/`)과 주체 `AuthenticatedUser`, admin은 쿠키 `KHARMINE_ADMIN_SESSION`(경로 `/admin`)과 주체 `AuthenticatedOperator`를 쓴다. admin의 `OperatorStateFilter`는 주체가 운영자가 아니면 비로그인으로 처리한다. `SPRING_SESSION` 테이블은 두 앱이 같이 쓴다.
- **권한:** 그룹·역할·권한 표는 하나다. `GROUP_MEMBERS`에는 회원만(`user_group_member`), 그 밖의 그룹에는 운영자만(`operator_group_member`) 속한다. 운영 유스케이스는 `OperatorGuard`로 운영자 계정과 권한을 다시 확인한다.
- **작업자 기록:** 감사 로그·작업 요청·스케줄 변경·시세 설정·신고 처리·종목 매핑의 작업자는 운영자 열(`*_operator_id`)에 남는다. V0096 이전 기록은 그때의 회원 계정 열에 그대로 있다.
- **만들기:** 첫 운영자는 `deploy.sh bootstrap-admin`(로컬은 seed·`bootstrap-dev-user.sh`), 그다음은 `/admin/operators/new`. 운영자는 `/admin/password`의 일회용 링크로 비밀번호를 정한다.
