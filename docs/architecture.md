# 아키텍처 요약 (M0 시점)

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
| `backend/core` | api 프로세스. 응답 봉투, 요청 ID, 오류 처리, 인증 경계 |
| `backend/admin` | admin 프로세스. M0는 기동과 전부 거부만 |
| `backend/worker` | worker 프로세스. Spring Batch(JDBC JobRepository), 자동 실행 끔 |

의존 방향은 `core|admin|worker → common`뿐이다. Gradle `verifyModuleDependencies`와 ArchUnit `ArchitectureTest`가 `check`에서 검사한다.

## 정해 둔 경계

- **숫자:** `DecimalPolicy`(중간 나눗셈 18자리 HALF_EVEN, 저장 시 컬럼 scale). `domain`에 float/double 필드 금지(ArchUnit).
- **시간:** `Clock` 빈 주입. JVM 기본 시간대가 UTC가 아니면 시작 실패(`UtcTimeZoneGuard`). JDBC `connectionTimeZone=UTC`.
- **오류:** `{ error: { code, message, details }, meta: { requestId } }`. 프레임워크 메시지·스택트레이스는 내보내지 않는다.
- **인증:** api·admin 모두 기본 거부, CSRF 유지, 기본 사용자·임시 비밀번호 없음. 로그인 수단은 M1.
- **DB 계정:** 마이그레이션 계정(DDL)과 런타임 계정(SELECT/INSERT/UPDATE/DELETE)을 나눈다. 앱은 `ddl-auto=validate`, 시작 시 Flyway를 돌리지 않는다.
- **시세:** `MarketDataAdapter` 인터페이스만 있다. 구현(MOCK)은 M2.

## M3에서 더한 것 (포트폴리오·리포트)

- **평가:** `domain/portfolio/PortfolioValuation`이 순수 함수로 현재 비중·이탈(%p)·허용 판정을 낸다. `PortfolioEvaluator`가 저장된 배정·원장·계획·가격만 읽어 입력을 고정하고, worker가 그 결과를 불변 스냅샷으로 저장한다. 포인터는 더 새 입력일 때만 옮긴다. 요청 스레드는 제공자를 부르지 않는다.
- **재계산 요청:** 평가 입력을 바꾸는 유스케이스(거래, 배정, 계획 발행, 계좌 보관·삭제)가 같은 트랜잭션에서 `PORTFOLIO_RECALCULATE` 작업을 큐에 넣는다. 시세 갱신 뒤에는 worker가 넣는다.
- **리포트 본문:** 발행본은 S3(`integrations/storage`), 초안·메타·목차·태그는 MySQL. 발행은 PENDING 커밋 → 업로드 → 한 트랜잭션(버전/리비전 생성 + ATTACHED) 순서다. 읽을 때 SHA-256을 다시 확인한다. 저장소 설정은 api·worker·seed만 받는다.
- **잠금 순서:** 계좌 → 포트폴리오(ID 순) → 슬롯(ID 순) → 리포트.
- **Markdown:** 화면은 `shared/markdown/SafeMarkdown` 하나로만 그린다(원시 HTML 해석 없음 + 허용 목록). 제목 id는 서버와 같은 규칙의 `sec-N`.

자세한 결정은 ADR 0011.
