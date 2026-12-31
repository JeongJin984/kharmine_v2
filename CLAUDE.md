# CLAUDE.md — Kharmine

여러 계좌에 흩어진 보유 자산을 사용자가 직접 기록하고, 목적별 포트폴리오로 묶어 목표 비중 대비 이탈(%p)을 시세로 보여 주는 멀티유저 웹 앱. 선택형 가명 커뮤니티가 있다. **매매·주문 기능은 없다.**

## 기준 문서

`spec/`과 `ui/`의 분리 문서가 유일한 기준이다. 문서끼리 충돌하거나 비어 있으면 추측으로 메우지 말고 사용자에게 묻고, 결정은 `docs/adr/`에 남긴다. 원본 `KHARMINE_DEVELOPMENT_SPEC.md`는 더 이상 기준이 아니다.

```text
spec/core/    사용자 서비스 (React 앱 + REST API + 워커)
spec/admin/   어드민 (Thymeleaf, 별도 admin 앱의 /admin/**)
ui/           HTML 와이어프레임 = 화면 배치 기준 (Figma 없음)
```

| 문서 | 역할 |
|---|---|
| `KHARMINE_SPEC.md` | 제품 규칙만 (무엇을·왜). 불변조건 INV, 게이트 GATE |
| `KHARMINE_CODE_ARCHITECTURE.md` | 구현 방법. 스택, 저장소 구조, 시세 어댑터, **마일스톤(코어 9장)**, 보안, 배치 엔진(12장) |
| `KHARMINE_REST_API.md` (core) / `KHARMINE_WEB.md` (admin) | REST 엔드포인트 / Thymeleaf 화면·폼 라우트 |
| `KHARMINE_DB.md` | MySQL 테이블·제약·인덱스. 공통 규약과 작업 큐·Spring Batch 메타는 core 9장 |
| `KHARMINE_TEST.md` | Mock 시나리오, fixture 기대값, 인수 테스트 AT-xx, 마일스톤별 필수 AT(7장) |
| `KHARMINE_GLOSSARY.csv` | 용어 사전 (UTF-8 BOM). 코드 이름은 여기 용어를 따른다 |
| `ui/*/KHARMINE_SCREENS.md`, `wireframes/*.html` | 화면 목록과 배치. `[추정]` 표시는 확정 전 |

공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 core에 있고, admin 문서는 `../core/`를 참조한다.

## 읽는 순서

1. `spec/core/KHARMINE_SPEC.md` 0~3장 (원칙, 범위, 설계 결정)
2. `spec/core/KHARMINE_CODE_ARCHITECTURE.md` 1~3장, 6장, 9장
3. 지금 작업하는 마일스톤에 해당하는 SPEC 장, REST_API, DB, TEST 7장의 AT
4. 화면 작업이면 `ui/` 해당 와이어프레임
5. 어드민 작업이면 `spec/admin/` 같은 순서로

문서 전체를 매번 읽지 말고, 지금 작업에 필요한 장만 읽는다.

## 핵심 결정 (바꾸지 말 것)

- **모듈:** backend는 서비스별 Gradle 모듈 5개만 둔다(jay 2026-12-21, `mcp`는 2026-12-29): `common`(도메인·JPA·Flyway·시세·S3 공용 라이브러리), `core`(사용자 REST API 실행 앱), `admin`(Thymeleaf 어드민 실행 앱, 별도 프로세스), `worker`(Spring Batch 실행 앱), `mcp`(AI 앱이 붙는 `/mcp` 실행 앱). 첫 버전은 api·admin·worker·mcp를 하나씩 띄운다. 모듈을 더 쪼개지 않는다. core는 admin 없이 동작해야 한다.
- **어드민:** Thymeleaf 서버 렌더링, 별도 admin 앱이 `/admin/**`를 서빙. **운영자 계정은 서비스 회원 계정과 테이블·로그인·세션 쿠키가 따로다**(jay 2026-12-30, ADR 0039). 한쪽 계정·세션으로 다른 쪽에 들어갈 수 없다. React·JSON Admin API 없음. PRG, 1회용 제출 토큰, hidden version 필드.
- **사용자 앱:** React 19 + TypeScript + Vite, TanStack Query. 서버 계산값만 표시한다.
- **백엔드:** Java 21, Spring Boot 4.x 정식(Boot BOM 버전 고정), Spring Security + Spring Session JDBC, JPA, Gradle KTS.
- **DB:** MySQL 9.7 LTS(안 되면 8.4 LTS로 내리고 ADR 기록), Flyway, `ddl-auto=validate`. 테스트는 Testcontainers MySQL, H2 금지.
- **데이터 출처:** 사용자가 계좌·보유·거래를 직접 입력하고, 보유 = 거래 원장 합계다. 시세·종목 마스터·환율은 `MarketDataAdapter` 하나로만 받는다(P0 `MOCK`, P1 `LS_SEC` 시세 TR). 예외로 **계좌 불러오기**(jay 2026-12-28, ADR 0020)는 사용자가 그때 넣은 증권사 키로 잔고를 한 번 읽어 보여 주고, 사용자가 고르면 원장에 저장한다. 자동 동기화는 없다.
- **시세 갱신:** 화면을 열 때와 갱신 버튼으로 `POST /market-data/refreshes` → 202 → 워커가 처리. 종목별 60초 캐시, single-flight, 전역 토큰 버킷, 버튼 30초 쿨다운. **GET API와 요청 스레드는 제공자를 절대 부르지 않는다.** 유일한 예외는 `POST /account-imports/preview`다(키를 큐에 넣으면 저장되기 때문, ADR 0020).
- **배치:** Spring Batch 6.x, JDBC JobRepository를 명시적으로 켠다(기본은 resourceless). `spring.batch.job.enabled=false`. 우리 큐 테이블은 `job_*`, 메타는 `BATCH_*`(schema-mysql.sql 그대로 Flyway에). PRICE_REFRESH는 LIGHTWEIGHT로 Batch를 거치지 않는다. JVM `-Duser.timezone=UTC`.
- **투자 논리 = 리포트:** 계획 버전마다 제목·요약·Markdown 본문을 가진 리포트. 전용 뷰어 `/portfolios/:id/plans/:versionNumber/report`(목차·목표 비중 표·버전 이동·인쇄)로 읽고, 시세·평가는 넣지 않는다. 계획과 별개인 추가 리포트(태그로 정리, 포트폴리오당 최대 100개, 불변 리비전 rN)도 여러 개 쓸 수 있다. 목록은 태그(ALL/ANY)·종목·상태 필터와 keyset 페이지네이션. 발행된 본문은 S3, 메타·목차·태그·초안은 MySQL(DB 6.1, ARCH 5.1). 리포트는 목표·평가에 영향이 없다. 투자 논리는 소유자만 보고, 추가 리포트는 작성자가 공개한 것만 다른 회원이 본다(기본 비공개, core SPEC 8장, ADR 0029).
- **AI 연결(MCP, ADR 0031·0032):** 사용자가 만든 AI 연결 키로 사용자의 AI 앱이 `mcp` 앱에 붙어 **가상** 계좌·자산·포트폴리오·리포트 초안을 조회·생성·수정·삭제한다. 실물 계좌·자산과 실물 자산이 담긴 적이 있는 포트폴리오는 읽기도 막고 없는 것처럼 답한다(INV-23). 발행·공개 도구를 만들지 않는다. Kharmine이 AI를 부르지 않는다.
- **숫자·시간:** 금액·수량·환율은 `BigDecimal`/`DECIMAL`, float/double 금지. UTC `Instant` 저장, 테스트는 주입 `Clock`.

## 보안 규칙 (어기면 빌드 실패로 취급)

- 사용자의 증권사 앱키는 계좌 불러오기 요청에서만 받고 **절대 저장하지 않는다**: DB·큐·멱등 기록·캐시·세션·로그·오류·응답·브라우저 저장소 어디에도 두지 않고, 그 요청이 끝나면 버린다(INV-21). 증권사 비밀번호·계좌번호는 받지 않는다. 잔고 조회 TR만 쓰고 주문 TR 코드는 만들지 않는다.
- 운영자 시세 키는 비밀 저장소 참조(`MARKET_DATA_APP_KEY_REF`/`_SECRET_REF`)로만 주입한다. DB·로그·응답·화면에 두지 않는다.
- 시세 제공자에 사용자 정보를 보내지 않는다(INV-11).
- 비밀값과 금융 원본 데이터를 로그나 외부 DTO에 넣지 않는다.
- Mock 시세를 실제 시세처럼 표시하지 않는다. GATE-02·05 승인 전에는 실제 시세를 다른 사용자에게 보여 주지 않는다.
- 고정 admin/admin, 커밋된 기본 비밀번호, 가짜 JWT, 프런트만의 권한 검사를 만들지 않는다.

## 마일스톤

순서대로 진행한다: **M0 저장소 → M1 인증·소유권(+어드민 IAM) → M2 원장·시세 → M3 포트폴리오 → M4 커뮤니티 → M5 Admin → M6 P0 인수 → M7 P1 실제 시세 → M8 AI 연결(MCP) → M9 수익률 그래프.** 작업 내용과 완료 기준은 `spec/core/KHARMINE_CODE_ARCHITECTURE.md` 9장과 `spec/admin/KHARMINE_CODE_ARCHITECTURE.md` 3장, 필수 AT는 `spec/core/KHARMINE_TEST.md` 7장에 있다. M0~M6은 외부 키 없이 Mock만으로 끝나야 한다.

한 마일스톤은 코드·Flyway 마이그레이션·테스트·문서를 함께 만든다. 앞 마일스톤의 필수 AT가 통과하기 전에 다음으로 넘어가지 않는다.

## 진행 기록

- `docs/implementation-status.md`: `| 요구사항 | 상태 | 구현 파일 | 테스트 | 제한·다음 작업 |`
  상태는 `NOT_STARTED`, `IN_PROGRESS`, `IMPLEMENTED_MOCK`, `IMPLEMENTED`, `BLOCKED_EXTERNAL`, `DEFERRED` 중 하나.
- TODO 메서드, 무조건 성공 API, 가짜 CRUD, 화면만 있는 기능은 `IMPLEMENTED`가 아니다.
- 결정은 `docs/adr/NNNN-제목.md` (ID/배경/대안/선택/영향/되돌리기/관련 요구사항). 의존성 버전 근거는 `docs/dependencies.md`.
- 완료 보고에는 실제로 실행한 명령, 통과·실패한 테스트, 남은 범위를 나눠 적는다. 실행하지 못한 테스트는 `미실행`과 이유를 쓰고 통과로 적지 않는다.

## 작업 규칙

- 저장소 구조와 모듈 경계는 ARCH 6장을 따른다. common의 `domain` 패키지는 Spring·JPA·Controller·외부 DTO를 모르고(ArchUnit으로 검사), 시세 제공자·S3 코드는 common의 `integrations` 패키지에만 둔다. Controller에서 계산하거나 원장을 합산하지 않는다.
- 의존성 버전은 정식 패치로 고정한다. `latest`·`+`·SNAPSHOT 금지. Security·Batch 버전은 Boot BOM을 따른다. 버전 정보는 기억에 기대지 말고 공식 문서로 확인한다.
- 테스트 실패 시 실패한 테스트만 다시 돌리며 고친다. 불변조건(INV) 테스트를 끄거나 건너뛰어 통과시키지 않는다.
- 스펙과 다르게 구현해야 할 이유가 생기면 먼저 멈추고 묻는다. 스펙 문서를 고쳐야 하면 해당 문서만 고치고, SPEC에는 제품 규칙만, 구현 방법은 CODE_ARCHITECTURE에 쓴다.
- 커밋은 마일스톤 안의 작은 단위로, 메시지에 관련 요구사항·AT ID를 적는다.
