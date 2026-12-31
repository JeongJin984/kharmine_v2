# Kharmine 코어 REST API

> **문서 구성:** `spec/core/`(코어)와 `spec/admin/`(어드민) 두 폴더에 같은 이름의 문서가 한 벌씩 있다. SPEC(제품 규칙)·REST_API·DB·TEST·CODE_ARCHITECTURE·GLOSSARY. 단, 어드민은 Thymeleaf 서버 렌더링 화면이라 REST_API 대신 `KHARMINE_WEB.md`(화면·폼 라우트)를 둔다. 공통 규약(API 규칙, DB 공통 규약, 테스트 원칙, 스택)은 코어에 두고 어드민은 코어를 따른다. 코어는 어드민 없이도 동작해야 한다.
> **기준 문서:** 이 분리본이 기준이다(jay, 2026-12-21). 처음 `KHARMINE_DEVELOPMENT_SPEC.md` v1.0.0에서 나눴지만 원본은 더 이상 기준이 아니다.
> 이 문서는 공통 REST 규칙과 사용자 API 계약을 다룬다. Admin은 Thymeleaf 서버 렌더링 화면이라 JSON API가 없다(화면·폼 라우트는 `../admin/KHARMINE_WEB.md`). OpenAPI 3.x(`docs/openapi.yaml`)와 계약 테스트로 구현한다.

---

## 1. REST 규칙

### 1.1 기본

- Base URL `/api/v1`. JSON UTF-8(`Content-Type: application/json`). 버전은 경로로만 관리한다.
- 공개 식별자는 UUID 문자열. 시간은 UTC ISO 8601(`2026-12-21T14:59:00Z`), 날짜는 `YYYY-MM-DD`.
- 금액·수량·가격·환율·비율은 Decimal **문자열**, 건수·페이지 크기·버전은 정수. 값이 없으면 `null`(`"0"`으로 대체 금지).
- 필드 이름은 camelCase, Enum 값은 UPPER_SNAKE_CASE.

### 1.2 리소스 이름

- 경로는 **복수형 명사 + kebab-case**: `/portfolios`, `/asset-slots`, `/audit-logs`. 동사 경로(`/archive`, `/publish`, `/restart`)는 쓰지 않는다.
- 계층은 소유 관계가 분명할 때만 중첩한다(최대 2단계): `/portfolios/{portfolioId}/allocations`. 이미 고유 ID가 있는 하위 리소스는 최상위 경로로도 접근한다: `/allocations/{allocationId}`.
- 현재 사용자 리소스는 `/me` 아래에 둔다. 요청 본문의 사용자 ID는 신뢰하지 않는다.
- 상태 변경은 (a) 리소스의 상태 필드를 `PATCH`로 바꾸거나 (b) 그 행위를 기록하는 **하위 리소스를 `POST`로 생성**해서 표현한다. 예: 계획 발행 = `POST /portfolios/{id}/plans`, 작업 재시작 = `POST /admin/jobs/{id}/operations`.
- 단일 하위 리소스(1:1)는 단수형: `/plan-draft`, `/suspension`, `/community-restriction`, `/badge-preferences`.

### 1.3 메서드 의미

| 메서드 | 용도 | 멱등 | 성공 응답 |
|---|---|---|---|
| GET | 조회. 상태 변경·외부 호출 금지 | O | 200 |
| POST | 컬렉션에 새 리소스 생성, 비동기 작업 접수 | X → `Idempotency-Key`로 보장 | 201 + `Location`, 비동기는 202 + `Location` |
| PUT | 리소스 전체 교체(또는 1:1 리소스 생성) | O | 200 (생성 시 201) |
| PATCH | 일부 필드 변경(JSON Merge Patch, `application/merge-patch+json`) | 조건부(If-Match) | 200 |
| DELETE | 삭제·종료·해제 | O | 204 |

- 202 응답의 `Location`은 상태를 조회할 리소스(`/me/jobs/{id}`)를 가리킨다.
- 같은 리소스에 대한 PUT·PATCH·DELETE는 `If-Match`가 필요한 경우 표에 `M`으로 표시한다.

### 1.4 요청 헤더

| 헤더 | 용도 |
|---|---|
| `Cookie` (세션) | 인증. 토큰을 `localStorage`나 `Authorization` 헤더로 다루지 않는다 |
| `X-CSRF-TOKEN` | 모든 변경 요청(POST·PUT·PATCH·DELETE). `GET /csrf-token`으로 발급 |
| `If-Match` | 낙관적 잠금(`M`). 누락 428, 불일치 412 |
| `Idempotency-Key` | 생성·작업 접수 중복 방지(`I`). 표에 표시 |
| `X-Request-Id` | 선택. 없으면 서버가 발급해 응답 `meta.requestId`로 반환 |

### 1.5 응답 형식

```json
// 단건
{ "data": { "id": "…" }, "meta": { "requestId": "…" } }
// 목록
{ "data": { "items": [ … ], "nextCursor": "…" }, "meta": { "requestId": "…" } }
// 오류
{ "error": { "code": "TARGET_WEIGHT_SUM_INVALID", "message": "목표 비중의 합계는 100%여야 합니다.", "details": { "sum": "95.000000" } },
  "meta": { "requestId": "…" } }
```

- 응답 헤더: 수정 가능한 리소스 GET은 `ETag`, 생성은 `Location`, 금융·세션·관리자·개인화 커뮤니티 응답은 `Cache-Control: no-store`.
- 오류 응답에 스택트레이스·SQL·비밀값을 넣지 않는다. 엔티티를 직접 직렬화하지 않는다.

### 1.6 상태 코드

| 코드 | 의미 |
|---|---|
| 200 / 201 / 202 / 204 | 성공 / 생성 / 비동기 접수 / 본문 없음 |
| 400 | 본문·쿼리 스키마 위반, 다른 필터에 cursor 재사용 |
| 401 | 인증 필요·로그인 실패 |
| 403 | 기능 권한 부족, CSRF 실패, 최근 재인증 필요 |
| 404 | 없음 **또는 타인의 비공개 리소스**(존재 여부를 숨김) |
| 409 | 리소스 충돌(배정 중복, 멱등키 재사용, 작업 상태 충돌) |
| 412 / 428 | `If-Match` 버전 불일치 / 누락 |
| 422 | 업무 검증 실패 |
| 429 | 요청 제한(`Retry-After` 포함) |
| 501 | 실연동이 구현되지 않은 Provider |

### 1.7 조회 쿼리 규칙

- 필터: 리소스 필드 이름을 쿼리로 사용. 예: `GET /assets?accountId=…&currency=USD&allocationStatus=UNALLOCATED`.
- 정렬: `sort=field,-field`(앞에 `-`면 내림차순). 허용 목록 밖 필드는 400.
- 페이지네이션: `limit`(기본 20, 최대 100) + `cursor`(keyset). 거래·게시글·감사 로그는 필수 keyset. 응답 `nextCursor`가 `null`이면 마지막 페이지.
- 거래 기본 정렬은 `tradeDate DESC, createdAt DESC, entryId DESC`이며 cursor에 세 값을 모두 담는다.
- cursor는 필터·정렬·범위·인증 주체에 결합된다. cursor 안의 ID가 접근 권한을 대체하지 않는다. 정확한 전체 건수는 기본 제공하지 않는다.

### 1.8 낙관적 잠금

- ETag 형식: 일반 `"v{n}"`, 계획 초안 `"draft-v{n}"`, 배정 `"allocation-v{n}"`.
- 412를 받은 클라이언트는 새 ETag로 자동 덮어쓰지 않고 서버 값과 사용자 입력을 비교하게 한다.
- 여러 집계 루트를 바꾸는 요청은 ID 순서로 행 잠금을 획득한다.

### 1.9 멱등성 (`I`)

- 범위 `(actor, method, route template, key)`. body와 경로 ID를 포함한 canonical request hash를 저장한다.
- 같은 키·같은 내용 → 처음 결과를 다시 반환. 같은 키·다른 내용 → `409 IDEMPOTENCY_KEY_REUSED`. 동시 요청은 고유 제약으로 1개만 생성.
- 저장 수명 24시간. 재응답 때도 현재 계정 상태·권한·소유권을 다시 검사한다. 비밀번호·세션·인증 토큰 요청은 대상에서 제외.

### 1.10 보안

- 모든 요청에서 서버가 권한과 소유권을 검사한다. 소유 조건은 쿼리에 포함(`findByIdAndOwnerUserId`). 대량 요청은 모든 대상을 검사한다.
- 이메일·비밀번호·토큰은 쿼리 문자열이 아니라 body로만 받는다. 비밀번호 설정 링크의 토큰은 URL 조각(#) 뒤에 두고 처리 즉시 주소에서 제거한다.
- 비동기 작업이 나중에 실패해도 최초 HTTP 응답 코드는 바뀌지 않는다. 실패는 작업 리소스의 `errorCode`로 확인한다.

---

## 2. 사용자 API

표 기호: `I` = Idempotency-Key 필수, `M` = If-Match 필수, `R` = 최근 재인증 필요.

### 2.1 인증·내 계정

| 메서드 | 경로 | 권한·조건 | 성공 | 설명 |
|---|---|---|---|---|
| GET | `/csrf-token` | 없음 | 200 | 현재 세션 CSRF 토큰과 헤더 이름. 캐시 금지 |
| POST | `/sessions` | 없음 | 201 | 로그인. 세션 ID 회전, 이후 CSRF 토큰 재요청 |
| DELETE | `/sessions/current` | 로그인 | 204 | 로그아웃 |
| POST | `/reauthentications` | 로그인 | 201 | 민감 작업 전 비밀번호 재확인(5분 유효) |
| POST | `/password-resets` | 없음 | 201 | 관리자가 발급한 일회용 토큰 + 새 비밀번호. 새 계정이면 이때 ACTIVE가 된다. 성공 시 전 세션 폐기·AI 연결 키 삭제 |
| PUT | `/me/password` | 로그인 | 204 | 현재 비밀번호 확인 후 변경 |
| GET | `/me` | 로그인 | 200 | 본인 프로필·상태·권한·라벨 설정. `accountImportEnabled`는 계좌 불러오기가 이 환경에서 켜져 있는지이고, 꺼져 있으면 화면은 그 버튼을 그리지 않는다 |
| PATCH | `/me` | 로그인, M | 200 | 닉네임 수정 |
| GET | `/me/sessions` | 로그인 | 200 | 본인 세션 목록 |
| DELETE | `/me/sessions/{sessionManagementId}` | 로그인 | 204 | 본인 세션 하나 종료 |
| DELETE | `/me/sessions?scope=others` | 로그인 | 204 | 현재 세션 외 전부 종료 |
| POST | `/me/withdrawal-requests` | 로그인, R, I | 202 | 탈퇴 요청. 라벨 중단, 삭제 작업 생성 |
| GET | `/me/ai-keys` | 로그인 | 200 | 내 AI 연결 키 목록(이름·끝 4자·만든 때·만료·마지막 사용). 원문은 없다 |
| POST | `/me/ai-keys` | 로그인, R | 201 | AI 연결 키 만들기. 본문 `{name}`. `key`는 이 응답에서만 나온다. 5개 초과 422 |
| DELETE | `/me/ai-keys/{keyId}` | 로그인 | 204 | AI 연결 키 지우기. 바로 막힌다 |

- 운영자 MFA는 어드민 화면(`/admin/mfa`)에만 있다. REST API는 없다.
- AI 앱이 키로 붙는 `POST /mcp`는 REST API가 아니라 별도 앱이다(ARCH 14장). 키로는 이 문서의 API를 쓸 수 없다.

### 2.2 계좌·거래·자산·시세

| 메서드 | 경로 | 권한·조건 | 성공 | 설명 |
|---|---|---|---|---|
| GET | `/accounts` | `account:read:own` | 200 | 본인 기록용 계좌 목록(`status` 필터). `kind`: `REAL`(증권사에서 불러옴)·`VIRTUAL`(직접 만듦) |
| POST | `/accounts` | `account:manage:own`, I | 201 | 계좌 만들기 `{name, institutionLabel?, memo?, tradeAffectsCashDefault}` |
| GET | `/accounts/{accountId}` | `account:read:own` | 200 | 계좌 상세·보유·현금·마지막 입력일 |
| PATCH | `/accounts/{accountId}` | `account:manage:own`, M | 200 | 이름·기관명·메모·기본값 변경, `{"status":"ARCHIVED"}` 보관, `{"status":"ACTIVE"}` 보관 해제(활성 20개 초과면 422 `ACCOUNT_LIMIT_EXCEEDED`) |
| DELETE | `/accounts/{accountId}` | `account:manage:own`, R, M | 204 | 삭제(거래·배정 이력 포함, 재계산 요청) |
| POST | `/account-imports/preview` | `account:manage:own`·`transaction:write:own`·`portfolio:write:own` | 200 | 계좌 불러오기 1단계 `{broker, appKey, appSecret}`. 증권사 잔고를 한 번 읽어 보여 주고 저장하지 않는다. 키는 응답과 함께 버린다. 사용자당 분당 5회. `no-store` |
| POST | `/account-imports` | `account:manage:own`·`transaction:write:own`·`portfolio:write:own`, I | 201 | 계좌 불러오기 2단계 `{broker, name, holdings[{instrumentId, quantity, averageCost?}], cash[{currency, amount}]}`. 계좌 하나와 그 계좌 전체가 배정된 포트폴리오 하나를 원자적으로 만든다. 키는 받지 않는다 |
| GET | `/transactions` | `transaction:read:own` | 200 | 최신 리비전 목록(keyset). 종목 거래는 symbol·instrumentName 포함. 필터 accountId·instrumentId·entryType·기간 |
| POST | `/transactions` | `transaction:write:own`, I | 201 | 거래 입력. 유형별 필수 필드 검증, 결과 수량 음수면 422 `NEGATIVE_HOLDING`, 결과 현금이 음수면 422 `NEGATIVE_CASH`(정정·삭제도 같다). 매수에 `depositShortfall=true`를 주면 모자란 금액의 CASH_IN을 함께 기록한다(한 트랜잭션). 나눠 배정한 자산이 줄면 `allocationReductions: [{allocationId, quantity}]`로 어느 배정에서 줄일지 정하고, 줄인 뒤에도 배정 합계가 보유보다 많으면 422 `ALLOCATION_EXCEEDED`(정정·삭제도 같다). 매수·입금에 `portfolioId`를 주면 산 수량(입금액)을 그 포트폴리오의 몫에 더한다(한 트랜잭션). `portfolioQuantity`를 함께 주면 몫을 그 수량으로 맞춘다. 매수에 `portfolioRestAccountId`를 더하면 산 수량은 매수 계좌의 몫에 더하고, 나머지(`portfolioQuantity` − 산 수량)는 그 계좌의 같은 종목 보유분에서 담는다. 다른 포트폴리오에 전량 배정된 자산이면 409 `ALLOCATION_CONFLICT`이고, `fixWholeAllocation=true`면 그 배정을 사기 전 수량으로 고정하고 담는다 |
| POST | `/transactions/previews` | `transaction:write:own` | 200 | 저장 전 결과 보유·현금 미리보기(저장 안 함). `tradeAmount` = 수량 × 단가, 현금이 모자라면 `cashShortfall`. 외화면 저장된 환율 `fxRate`·`fxRateAsOf`와 모자란 금액(입금이면 입금액)의 원화 `cashNeededKrw`. 나눠 배정한 자산이 줄면 `allocationImpacts`에 자산별 미배정 수량·배정 목록·더 줄여야 하는 수량 |
| PATCH | `/transactions/{entryId}` | `transaction:write:own`, M | 200 | 정정(새 리비전) |
| DELETE | `/transactions/{entryId}` | `transaction:write:own`, M | 204 | 삭제(삭제 리비전) |
| GET | `/transactions/{entryId}/revisions` | `transaction:read:own` | 200 | 정정·삭제 이력 |
| GET | `/assets` | `account:read:own` | 200 | `view=ACCOUNT\|INSTRUMENT`, 필터 accountId·institutionLabel·market·currency·instrumentId·allocationStatus. 항목마다 `allocations`(quantity가 null이면 전량)·`unallocatedQuantity`·`allocationStatus`(ALLOCATED·PARTIAL·UNALLOCATED), 종목이면 `averageCost`(이동평균 단가)·`returnPct`(그 대비 수익률 %). `filteredSubtotal`과 `unfilteredSummary` 구분. 수량 0인 항목도 목록에 있고, 합계의 금액·상태·최신성에는 넣지 않는다 |
| GET | `/asset-slots` | `account:read:own` | 200 | 배정 가능한 슬롯 목록 |
| GET | `/instruments` | 로그인 | 200 | 종목 카탈로그 검색(시장·코드·이름) |
| GET | `/instruments/{instrumentId}/quote` | 로그인 | 200 | 종목의 저장된 마지막 가격·기준시각·최신성(받은 적 없으면 null·MISSING). 제공자를 부르지 않는다 |
| GET | `/market-data/status` | 로그인 | 200 | 시세 구분(MOCK/LIVE)·마지막 갱신 시각·최신성, `pastFxRateDate`(내 외화 자산의 환율이 오늘 고시가 아니면 그 고시일, 아니면 null)(제공자 이름·키 미포함) |
| POST | `/market-data/refreshes` | 로그인 | 202 | 시세 갱신 요청 `{"scope":"DASHBOARD"\|"ASSETS"\|"ACCOUNT"\|"PORTFOLIO"\|"INSTRUMENT","targetId"?,"trigger":"PAGE_OPEN"\|"BUTTON"}`. 서버가 범위에서 종목을 정한다. `INSTRUMENT`는 고른 종목 하나(보유하지 않아도 됨, 사용자당 분당 20회). 60초 안에 받은 종목은 건너뜀. 버튼은 사용자당 30초 1회(초과 429) |
| GET | `/market-data/refreshes/{refreshId}` | 로그인 | 200 | 진행 상태 `QUEUED/RUNNING/DONE/PARTIAL/FAILED`, 갱신된 종목 수, 재계산 작업 ID. `refreshId` = PRICE_REFRESH `job_request` ID(본인 것만). 상태 매핑: QUEUED→QUEUED, RUNNING·STOP_REQUESTED→RUNNING, SUCCEEDED→DONE, PARTIAL_FAILED→PARTIAL, 그 밖→FAILED |
| GET | `/me/jobs/{jobRequestId}` | 로그인 | 200 | 본인에게 귀속된 재계산 작업 상태 |

- 시세 갱신은 위 `refreshes`로만 요청한다. GET 조회 API는 시세 제공자를 부르지 않는다(1.3). 사용자는 전역 스케줄 작업을 조회할 수 없다.
- **계좌 불러오기(CORE 6.1):** 요청 스레드에서 증권사를 부르는 유일한 API다. 키를 큐에 넣으면 DB에 저장되므로 worker에 넘기지 않는다. preview는 멱등키를 받지 않는다(키가 든 본문의 해시도 저장하지 않는다). 가져올 수 없는 종목은 `instrumentId=null`과 `unsupportedReason`(`CREDIT`·`NOT_A_STOCK`·`UNKNOWN_INSTRUMENT`·`FRACTIONAL_QUANTITY`), 해외 잔고를 읽지 못했으면 `overseasRead=false`. 꺼진 환경은 `501 PROVIDER_NOT_IMPLEMENTED`.
- 거래 입력·정정·삭제 응답에는 변경된 보유 요약과 재계산 작업 ID를 넣는다.

### 2.3 포트폴리오

권한: 조회 `portfolio:read:own`, 변경 `portfolio:write:own`.

| 메서드 | 경로 | 조건 | 성공 | 설명 |
|---|---|---|---|---|
| POST | `/portfolios` | I | 201 | 생성. 버전 0의 빈 초안도 함께 생성, `ETag` 반환 |
| GET | `/portfolios` | | 200 | 본인 목록. `kind`: 담긴 자산의 계좌 구분 `REAL`·`VIRTUAL`·`MIXED`, 비어 있으면 null |
| GET | `/portfolios/{portfolioId}` | | 200 | 상세·현재 평가·계획 상태. 항목의 `averageCost`는 담은 단가(상장 통화), `price`는 지금 가격(상장 통화, 현금·시세 없음·지원하지 않는 종목은 null), `returnPct`는 담은 단가 대비 수익률(%). `valuation`에 전체 `returnPct`·`profitKrw`·`returnExcludedCount`. `realizedProfitKrw`: 지금까지의 확정 손익(원화, 수익률 그래프의 수익금과 같은 식) |
| PATCH | `/portfolios/{portfolioId}` | M | 200 | 이름·설명 변경. `{"status":"ARCHIVED"}`이면 보관(배정 전부 종료, 되돌릴 수 없음, I 필요) |
| DELETE | `/portfolios/{portfolioId}` | M | 204 | 삭제. 본문 `{confirmName}`이 지금 이름과 다르면 400(`details.confirmName`). 딸린 기록까지 지우고 원장은 그대로다. 보관한 것도 된다 |
| GET | `/portfolios/{portfolioId}/allocations` | | 200 | 현재·과거 배정(`?active=true`) |
| POST | `/portfolios/{portfolioId}/allocations` | I | 201 | 여러 슬롯 배정(원자적). `assetSlotIds`는 전량, `shares: [{assetSlotId, quantity}]`는 그 수량·금액만큼. 전량 배정이 있거나 이 포트폴리오에 이미 배정된 슬롯이면 `409 ALLOCATION_CONFLICT`, 미배정 수량보다 많으면 422 `ALLOCATION_EXCEEDED` |
| POST | `/portfolios/{portfolioId}/allocations/previews` | | 200 | `{assetSlotId, quantity}`: 이 자산의 몫을 그 수량(0 이상)으로 바꾸면 어떻게 되는지. `currentQuantity`·`heldQuantity`·`unallocatedQuantity`·`increase`·`decrease`(매도·출금할 수량)·`shortfall`(더 사거나 입금할 수량). 저장하지 않는다 |
| PATCH | `/allocations/{allocationId}` | M, I | 200 | 하나만 지정: `{"portfolioId": "…"}` 본인 다른 포트폴리오로 이동(같은 자산의 일부 배정이 있으면 합침), `{"quantity": "30"}` 수량 변경, `{"whole": true}` 전량으로 변경 |
| DELETE | `/allocations/{allocationId}` | M | 204 | 활성 배정 종료 |
| GET | `/portfolios/{portfolioId}/plan-draft` | | 200 | 현재 초안(없으면 명시적 빈 상태), `ETag: "draft-vN"` |
| PUT | `/portfolios/{portfolioId}/plan-draft` | M | 200 | 초안 전체 저장. 합계 100이 아니어도 저장 가능 |
| POST | `/portfolios/{portfolioId}/plans` | M(초안 ETag), I | 201 | **계획 발행**: 초안을 불변 계획 버전으로 생성. 응답 planVersionId·versionNumber·effectiveFrom·recalculationRequestId |
| GET | `/portfolios/{portfolioId}/plans` | | 200 | 발행 버전 목록 |
| GET | `/portfolios/{portfolioId}/plans/{versionNumber}` | | 200 | 특정 버전(편집·복원용 원문: reportTitle·reportSummary·thesisMarkdown·targets) |
| GET | `/portfolios/{portfolioId}/plans/{versionNumber}/report` | | 200 | **리포트 뷰어용 읽기 모델**. 아래 표 참고. 불변이라 `ETag: "plan-vN"`, `Cache-Control: private, no-store` |
| POST | `/portfolios/{portfolioId}/reviews` | I | 201 | 점검 기록 작성(수정 불가, 정정은 새 기록) |
| GET | `/portfolios/{portfolioId}/reviews` | | 200 | 점검 기록 목록 |
| GET | `/portfolios/{portfolioId}/snapshots` | | 200 | 평가 이력. 금액을 비운 스냅샷은 금액 `null` + `redactionReason`(`ACCOUNT_DELETED`·`USER_WITHDRAWN`) |
| GET | `/portfolios/{portfolioId}/snapshots/{snapshotId}` | | 200 | 평가 상세·입력 요약 |
| GET | `/portfolios/{portfolioId}/returns` | | 200 | 수익률 그래프(SPEC 9장). `?interval=DAY\|WEEK\|MONTH`(기본 DAY), `?range=ONE_MONTH\|THREE_MONTHS\|ONE_YEAR\|ALL`(기본 THREE_MONTHS, ALL은 5년까지), `?market=ALL\|KR\|US`(기본 ALL = 종합. KR 국내 종목만, US 미국 종목만. ALL은 두 시장이 모두 끝난 전날까지). `points[]`: `date`(그 기간의 마지막 거래일)·`periodStart`(그 기간의 첫 날)·`returnPct`·`cumulativeReturnPct`(종가)·`openPct`·`highPct`·`lowPct`(캔들용, 조회 구간 첫 날 대비 누적 %)·`events[]`(`type` BUY·SELL·CASH_IN·CASH_OUT, 매매는 `symbol`·`name`·`quantity`, 입출금은 `currency`·`amount`, 5건까지)·`moreEventCount`. `ownPoints[]`(매입가 기준, `points`와 같은 묶음·메모): `returnPct`(매입가 대비 %)·`returnChangePp`(그 기간의 변화 %p)·`profit`(평가 손익 + 확정 손익)·`profitChange`·`unrealizedProfit`·`realizedProfit`(누적 확정 손익). `points[]`는 기준가다. `profitCurrency`(ALL·KR은 KRW, US는 USD), `excludedInstrumentCount`, `priceSource`(MOCK·LIVE·MIXED, 점이 없으면 null), `from`·`to`. 제공자를 부르지 않는다 |

- **본문 저장:** 계획 발행(`POST .../plans`)도 투자 논리 본문을 S3에 먼저 올리고 계획 버전을 만든다(DB 문서 6.1). S3 장애면 `503 REPORT_STORAGE_UNAVAILABLE`이고 계획 버전·재계산 요청이 생기지 않는다. `.../report` 조회는 서버가 S3에서 본문을 읽어 넣는다.
- **리포트 응답(`.../report`):** `portfolioId, portfolioName, versionNumber, effectiveFrom, changeReason, title, summary, thesisMarkdown, outline[{level(2|3), text, anchor}], targets[{key, label, targetWeightPct, tolerancePp}], readingMinutes, previousVersionNumber, nextVersionNumber`. `outline`과 `anchor`는 서버가 Markdown 제목에서 만든다(`sec-` + 순번, 사용자 텍스트로 id를 만들지 않음). 시세·평가액·현재 비중·이탈은 넣지 않는다. 버전 목록(`GET .../plans`) 항목에도 `title, summary, readingMinutes`를 넣어 카드 표시에 쓴다.
- **추가 리포트** (계획과 별개, 포트폴리오당 최대 100개, 태그로 정리):

| 메서드 | 경로 | 권한·조건 | 성공 | 설명 |
|---|---|---|---|---|
| GET | `/portfolios/{portfolioId}/reports` | | 200 | 포트폴리오 리포트 목록. `pinned`(현재 계획의 투자 논리 요약, 첫 페이지에만, 없으면 null) + `items` + `nextCursor`·`prevCursor`. 쿼리는 아래 목록 규칙 |
| GET | `/reports` | | 200 | 내 전체 추가 리포트. 같은 목록 규칙 + `portfolioId`(여러 개) 필터 |
| POST | `/portfolios/{portfolioId}/reports` | I | 201 | 생성. 본문 `{template: ANALYSIS 또는 REVIEW 또는 BLANK, tags: [이름…], instrumentIds: […]}`(템플릿 값은 저장 안 함). 없는 태그 이름은 만든다. `ETag` 반환. 한도 초과 `422 REPORT_LIMIT_EXCEEDED`·`TAG_LIMIT_EXCEEDED` |
| GET | `/reports/{reportId}` | | 200 | 메타 + 최신 발행본 읽기 모델(`?revision=N`이면 그 리비전). 필드는 투자 논리 리포트와 같고 `targets` 대신 `tags[{tagId, name}], instruments[], revisionNumber, planVersionNumberAtPublish, previousRevisionNumber, nextRevisionNumber`. 발행본이 없으면 `latestRevision: null`. 본문은 서버가 S3에서 읽어 넣는다(저장소 장애 `503 REPORT_STORAGE_UNAVAILABLE`) |
| PATCH | `/reports/{reportId}` | M | 200 | `tags`(전체 교체, 이름 목록)·`instrumentIds` 변경, `{"status":"ARCHIVED"}` 또는 `{"status":"ACTIVE"}` 보관·해제, `{"visibility":"PUBLIC"}` 또는 `{"visibility":"PRIVATE"}` 공개·비공개. 리비전을 만들지 않음 |
| DELETE | `/reports/{reportId}` | M | 204 | 삭제(되돌릴 수 없음, 파일은 30일 뒤 정리) |
| GET | `/reports/{reportId}/draft` | | 200 | 초안(`aiWritten`: 마지막으로 AI가 저장했는지), `ETag: "draft-vN"` |
| PUT | `/reports/{reportId}/draft` | M | 200 | 초안 저장(제목 없어도 저장 가능, DB 저장) |
| POST | `/reports/{reportId}/revisions` | M(초안 ETag), I | 201 | **발행**: 본문을 S3에 올린 뒤 불변 리비전 생성. 제목 필수. 그때의 계획 버전을 기록. 응답 revisionNumber·publishedAt. S3 실패 `503 REPORT_STORAGE_UNAVAILABLE`(리비전 안 생김, 같은 멱등키로 재시도 가능) |
| GET | `/reports/{reportId}/revisions` | | 200 | 리비전 목록(본문 없음, keyset) |
| GET | `/shared-reports` | | 200 | 회원들이 공개한 추가 리포트(내가 공개한 것 포함). 아래 공개 리포트 규칙 |
| GET | `/shared-reports/{reportId}` | | 200 | 공개 리포트의 최신 발행본(`report` 항목 + `bodyMarkdown, outline, readingMinutes`). 볼 수 없으면 404 |
| GET | `/shared-report-tags` | | 200 | 공개 리포트 태그 자동 완성. `?q=`(들어 있는 글자, 30자까지), 항목 `name, reportCount`, 많이 쓰인 순 10개. 볼 수 있는 공개 리포트의 태그만 |
| GET | `/report-tags` | | 200 | 내 태그 목록. `?q=`(접두 일치, 자동 완성), 항목 `tagId, name, reportCount`, 기본 정렬 `-reportCount,name` |
| PATCH | `/report-tags/{tagId}` | M | 200 | 이름 바꾸기. 정규화 후 같은 이름이 있으면 `409 TAG_CONFLICT` |
| DELETE | `/report-tags/{tagId}` | M | 204 | 태그 삭제(리포트에서 떼고 리포트는 남김) |

- **목록 규칙(두 목록 공통, 1.7을 따름):**
  - 필터: `tag`(tagId, 반복 가능, 최대 10개) + `tagMatch=ALL`(기본)·`ANY`, `instrumentId`, `status=ACTIVE`(기본)·`ARCHIVED`, (`/reports`만) `portfolioId`. 남의 tagId·portfolioId를 넣으면 결과 0건(존재 여부를 알려 주지 않음).
  - 정렬: `sort=-publishedAt`(기본, 미발행은 맨 뒤)·`-updatedAt`·`title`. 동점은 `id`로 끊는다.
  - 페이지: `limit` 10·20(기본)·50(그 밖은 400), `cursor`. 응답 `nextCursor`(없으면 마지막 페이지), `prevCursor`(첫 페이지면 null). cursor에는 정렬 키 + id + 방향이 들고, 필터·정렬·limit·인증 주체에 결합된다(다른 조건에 쓰면 400). 전체 건수는 주지 않는다.
  - 항목: `reportId, portfolioId, portfolioName, title, summary, tags[], latestRevisionNumber, latestPublishedAt, planVersionNumberAtPublish, hasUnpublishedDraft, status, visibility, hiddenByOperator`. 본문·목차는 넣지 않는다(목록은 S3를 읽지 않음).
- **공개 리포트 규칙(ADR 0029):**
  - 조건: `visibility=PUBLIC`, 상태 `ACTIVE`, 발행본 있음, 운영자가 숨기지 않음, 포트폴리오가 보관되지 않음, 작성자 계정 `ACTIVE`, 보는 사람이 차단하지 않은 작성자. 목록과 뷰어가 같은 조건을 쓰고, 맞지 않으면 이유 없이 404다.
  - 쿼리: `q`(포트폴리오 이름이나 리포트 제목에 들어 있는 글자), `tag`(태그 이름에 들어 있는 글자, 대소문자와 앞의 `#` 무시), `instrumentId`. 검색어는 120자까지, 특수문자는 글자 그대로 찾는다. `sort=-publishedAt`(기본)·`title`, `limit`·`cursor`는 위 목록 규칙과 같다.
  - 항목: `reportId, title, summary, portfolioName, author{publicProfileId, nickname}, mine, tags[](이름), instruments[], publishedAt`. 포트폴리오 ID·계획·초안·이전 리비전·보유·금액·비중은 넣지 않는다.
  - 공개는 발행본이 있는 활성 리포트만 된다(아니면 400). 운영자가 숨긴 리포트는 `403 FORBIDDEN`(`reason=CONTENT_HIDDEN`). 보관하면 `PRIVATE`으로 바뀐다. 커뮤니티 제한 중에는 공개, 공개 중인 리포트의 발행·태그·종목 변경이 `403 FORBIDDEN`(`reason=COMMUNITY_RESTRICTED`)이고 비공개·보관·삭제는 된다.
- `/reports/{id}`도 포트폴리오 소유자 조건으로 조회한다. 타인 것은 공개했어도 404(공개본은 `/shared-reports/{id}`). 보관된 포트폴리오의 리포트에 쓰기 요청은 `409 PORTFOLIO_ARCHIVED`.
- 리비전 복원은 계획과 같은 방식(`GET ...?revision=N` → `PUT .../draft`).
- **초안 미리보기**는 별도 API 없이 클라이언트가 편집 중인 내용을 같은 렌더러로 그린다(서버 저장 없음).
- 초안·발행의 `reportTitle`(1~120자, 발행 시 필수)·`reportSummary`(≤300자) 검증 실패는 `422 REPORT_INVALID`, `details`에 필드별 오류.
- **과거 계획 복원**: `GET .../plans/{versionNumber}`로 받은 내용을 `PUT .../plan-draft`로 저장한다(현재 초안 ETag 필요). 자동 발행하지 않는다.
- 다른 포트폴리오·슬롯의 소유권도 검사한다. 타인 리소스는 404.

### 2.4 커뮤니티

| 메서드 | 경로 | 권한·조건 | 성공 | 설명 |
|---|---|---|---|---|
| GET | `/posts` | `post:read` | 200 | `tag`(태그 이름에 들어 있는 글자, 대소문자와 앞의 `#` 무시, 30자까지)·`instrumentId`·`q`(제목·본문)·`sort`·cursor |
| GET | `/post-tags` | `post:read` | 200 | 태그 자동 완성. `?q=`(들어 있는 글자), 항목 `name, postCount`, 많이 쓰인 순 10개. 피드에 보이는 글의 태그만 |
| POST | `/posts` | `post:create`, I | 201 | 글 작성(`tags`·`instrumentId`는 선택) |
| GET | `/posts/{postId}` | `post:read` | 200 | 글 + 현재 공개 라벨 |
| PATCH | `/posts/{postId}` | `post:update:own`, M | 200 | 본인 글 수정(`title`·`bodyMarkdown`·`tags`, 뺀 항목은 그대로) |
| DELETE | `/posts/{postId}` | `post:delete:own` | 204 | 본인 글 삭제 |
| GET | `/posts/{postId}/comments` | `post:read` | 200 | 댓글(부모 글 접근 범위 적용) |
| POST | `/posts/{postId}/comments` | `comment:create`, I | 201 | 댓글 작성(대댓글은 `parentCommentId`, 1단계) |
| PATCH | `/comments/{commentId}` | `comment:update:own`, M | 200 | 본인 댓글 수정 |
| DELETE | `/comments/{commentId}` | `comment:delete:own` | 204 | 본인 댓글 삭제 |
| POST | `/community-reports` | `community-report:create`, I | 201 / 200 | 신고(대상 유형·ID·사유 코드·설명). 동일 미처리 신고는 새로 만들지 않고 기존 리소스를 200으로 반환. `/reports`는 포트폴리오 리포트 경로라 따로 둔다 |
| GET | `/me/blocks` | `block:manage:own` | 200 | 차단 목록 |
| PUT | `/me/blocks/{publicProfileId}` | `block:manage:own` | 204 | 차단(멱등) |
| DELETE | `/me/blocks/{publicProfileId}` | `block:manage:own` | 204 | 차단 해제 |
| GET | `/me/badge-preferences` | `badge:manage:own` | 200 | 라벨 공개 설정 |
| PUT | `/me/badge-preferences` | `badge:manage:own`, M | 200 | 전역 공개 여부·종목별 숨김 교체 |

- 다른 사용자의 보유정보를 조회하는 `/users/{id}/holdings` 같은 API는 만들지 않는다. 공개 라벨은 커뮤니티 조회 문맥에서만 반환한다.

---

## 3. 오류 코드

| 코드 | HTTP | 의미 |
|---|---:|---|
| `AUTHENTICATION_REQUIRED` | 401 | 로그인 필요 |
| `INVALID_CREDENTIALS` | 401 | 로그인 실패(계정 존재 여부 비노출) |
| `FORBIDDEN` | 403 | 기능 권한 부족 |
| `CSRF_INVALID` | 403 | CSRF 검증 실패 |
| `REAUTHENTICATION_REQUIRED` | 403 | 최근 재인증 필요 |
| `RESOURCE_NOT_FOUND` | 404 | 없음 또는 접근할 수 없는 비공개 리소스 |
| `ALLOCATION_CONFLICT` | 409 | 이미 배정된 슬롯(전량 배정이 있음, 같은 포트폴리오에 이미 있음) |
| `ALLOCATION_EXCEEDED` | 422 | 배정 합계가 보유보다 많아짐. 배정이면 details `available`, 항상 모자란 수량 `shortfall` |
| `IDEMPOTENCY_KEY_REUSED` | 409 | 같은 멱등키로 다른 내용 요청 |
| `JOB_ALREADY_RUNNING` | 409 | 충돌하는 작업 실행 중 |
| `TAG_CONFLICT` | 409 | 같은 이름의 태그가 이미 있음 |
| `ACCOUNT_KIND_MISMATCH` | 409 | 실물 계좌와 가상 계좌의 자산을 한 포트폴리오에 담으려 함(배정·이동·매수·입금). details `assetSlotId`·`portfolioId` |
| `PORTFOLIO_ARCHIVED` | 409 | 보관된 포트폴리오에 쓰기 요청 |
| `VERSION_CONFLICT` | 412 | `If-Match` 버전 불일치 |
| `PRECONDITION_REQUIRED` | 428 | `If-Match` 누락 |
| `TARGET_WEIGHT_SUM_INVALID` | 422 | 목표 비중 합계 오류 |
| `UNSUPPORTED_ASSET_BASIS` | 422 | 미지원 평가 기준 |
| `HISTORICAL_INPUT_UNAVAILABLE` | 422 | 과거 재계산 자료 부족 |
| `NEGATIVE_HOLDING` | 422 | 결과 보유 수량이 음수 |
| `NEGATIVE_CASH` | 422 | 현금을 0 아래로 더 줄임. details `shortfall`·`currency` |
| `ACCOUNT_LIMIT_EXCEEDED` | 422 | 활성 계좌 20개 초과 |
| `BROKER_CREDENTIALS_REJECTED` | 422 | 계좌 불러오기: 증권사가 키를 거부 |
| `AI_KEY_LIMIT_EXCEEDED` | 422 | AI 연결 키 5개 초과 |
| `REPORT_INVALID` | 422 | 리포트 제목·요약·본문 길이 위반(발행 시 제목 필수) |
| `REPORT_LIMIT_EXCEEDED` | 422 | 포트폴리오당 추가 리포트 100개 초과 |
| `TAG_LIMIT_EXCEEDED` | 422 | 사용자당 태그 200개 또는 리포트당 태그 10개 초과 |
| `NO_ELIGIBLE_TARGETS` | 422 | 실행 가능한 대상 없음 |
| `RATE_LIMITED` | 429 | 요청 제한 |
| `REPORT_INTEGRITY_FAILED` | 500 | 저장된 리포트 파일의 해시 불일치 |
| `PROVIDER_NOT_IMPLEMENTED` | 501 | 실연동 구현 없음 |
| `REPORT_STORAGE_UNAVAILABLE` | 503 | 리포트 파일 저장소(S3) 일시 장애 |
| `BROKER_UNAVAILABLE` | 503 | 계좌 불러오기: 증권사 응답 없음·읽을 수 없는 응답 |

Admin 화면에서 쓰는 오류 코드는 `../admin/KHARMINE_WEB.md` 3장.

### 원본 경로 대응표 (사용자 API)

REST 규격에 맞추며 바뀐 경로다. 나머지 경로는 원본과 같다.

| 원본 | REST_API |
|---|---|
| `GET /auth/csrf` | `GET /csrf-token` |
| `POST /auth/register` | 없앰. 계정은 관리자가 만든다(어드민 WEB 2.3, ADR 0036) |
| `POST /auth/verify-email` · `/auth/resend-verification` | 없앰(메일을 보내지 않는다, ADR 0036) |
| `POST /auth/login` · `/auth/logout` | `POST /sessions` · `DELETE /sessions/current` |
| `POST /auth/reauthenticate` | `POST /reauthentications` |
| `POST /auth/password-reset/request` · `/confirm` | 요청은 없앰(관리자가 링크를 발급한다) · `POST /password-resets` |
| `POST /auth/change-password` | `PUT /me/password` |
| `PATCH /me/profile` | `PATCH /me` |
| `POST /me/sessions/revoke-others` | `DELETE /me/sessions?scope=others` |
| `POST /me/withdrawal` | `POST /me/withdrawal-requests` |
| `GET /assets/slots` | `GET /asset-slots` |
| `POST /portfolios/{id}/archive` | `PATCH /portfolios/{id}` `{"status":"ARCHIVED"}` |
| `POST /allocations/{id}/move` | `PATCH /allocations/{id}` `{"portfolioId":…}` |
| `POST /portfolios/{id}/plan-draft/publish` | `POST /portfolios/{id}/plans` |
| `POST /portfolios/{id}/plan-draft/restore` | `GET .../plans/{n}` → `PUT .../plan-draft` |
