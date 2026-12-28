# ADR 0010: M2 원장·시세 구현 결정 (일부 확인 필요)

- **ID:** ADR-0010 (2026-12-22) — 1·2·3번은 **잠정, jay 확인 필요**
- **배경:** M2를 구현하며 스펙이 정하지 않았거나 문서와 글자 그대로는 다르게 한 부분을 모은다.
- **선택:**
  1. **보관된 계좌에 거래 입력 → `409 ACCOUNT_ARCHIVED`**(잠정 코드). REST_API 3장 표에는 포트폴리오용 `PORTFOLIO_ARCHIVED`만 있다.
  2. **ADJUSTMENT의 의미:** 저장하는 순간의 보유와 맞출 값의 차이를 부호 있는 값으로 기록한다(90 → 100이면 +10). 그 뒤 더 이전 날짜의 거래를 정정·삭제하면 합계는 다시 달라질 수 있다(조정은 "그 값으로 고정"이 아니라 "그만큼의 차이"). 보유는 날짜 순서와 무관한 합계다.
  3. **음수가 되는 모든 변경을 거부:** SELL·ADJUSTMENT뿐 아니라, 매수 거래의 정정·삭제로 결과 수량이 음수가 되는 경우도 `422 NEGATIVE_HOLDING`으로 거부한다(스펙은 SELL·ADJUSTMENT만 명시).
  4. (ADR 0025에서 이동평균으로 바뀜) **평균 단가:** 단가가 입력된 취득(OPENING_POSITION·BUY)의 수량 가중 평균. 단가 없는 취득이 하나라도 있으면 비운다. 매도는 평균 단가를 바꾸지 않는다. 보조 표시("입력 기준")용이다.
  5. (음수 현금 저장은 ADR 0021에서 거부로 바뀜) **평가 요약에서 음수 현금:** 그 슬롯은 `UNSUPPORTED`로 빼고, 요약도 `UNSUPPORTED`·총액 없음·확인된 금액만 표시한다.
  6. **원장·시세·큐 저장소는 명시적 SQL(JdbcClient):** 합산·잠금·`SKIP LOCKED`가 중심이라 JPA 엔티티를 두지 않았다. 낙관적 잠금은 `version` 조건 UPDATE로 한다. `app_user`·`public_profile`만 JPA다.
  7. **`idempotency_record`의 키 컬럼은 ASCII:** 고유 키 네 컬럼(각 VARCHAR(255))을 utf8mb4로 두면 InnoDB 인덱스 한도(3072바이트)를 넘는다. 길이는 문서대로 두고 문자셋만 ASCII로 했다. `Idempotency-Key`는 영문·숫자·`._~-` 8~128자만 받는다.
  8. **`job_schedule.config_version` 컬럼 추가:** 회차(`job_schedule_firing.config_version`)가 가리킬 현재 설정 버전. DB 문서의 표에는 이력 테이블에만 있다.
  9. **모의 시세 fixture 위치:** `backend/common/src/main/resources/mock-market-data/`(ARCH 6장의 루트 `fixtures/`가 아님). worker 이미지의 빌드 범위가 `backend/`라서다. 루트 `fixtures/README.md`가 위치를 안내한다.
  10. **큐 claim 방식:** 후보를 잠그지 않고 우선순위순으로 고른 뒤 기본키로 하나씩 `FOR UPDATE SKIP LOCKED`. 정렬이 들어간 잠금 조회는 훑은 행을 모두 잠가 다른 워커를 막기 때문이다.
  11. **PRICE_SYNC 동시 실행 배제:** 업무 잠금을 못 얻은 대상은 실패가 아니라 큐로 돌려놓는다. 3회 연속 임대 만료면 `RECOVERY_REQUIRED`.
  12. **저장 시각은 마이크로초로 잘라 저장:** DATETIME(6)이 반올림하면 저장된 시각이 원래 시각보다 뒤가 될 수 있어서다.
  13. **실연동 없는 제공자:** worker가 시작하지 않는다(`PROVIDER_NOT_IMPLEMENTED`). api에는 어댑터가 없어 501을 돌려줄 엔드포인트가 없다.
  14. **로컬 seed의 종목 카탈로그:** seed 단계가 모의 fixture의 종목 목록을 직접 넣는다(로컬·MOCK 전용). 운영 경로는 INSTRUMENT_SYNC 작업이다.
- **M3로 넘긴 것:** PORTFOLIO 범위 시세 갱신(지금은 400), 거래 입력 뒤 포트폴리오 재계산 요청(`recalculationJobId`는 항상 null), AT-40(평가 포인터 후퇴 금지), 보관·삭제 시 배정 종료와 스냅샷 금액 비우기, `/assets`의 배정 상태 필터, 지원하지 않는 종목 제외(AT-79).
- **아직 없는 것:** HOUSEKEEPING 스케줄 작업(보유 검증·재생성 유스케이스와 테스트는 있음), 종목 매핑 격리(`instrument_mapping_issue`) 기록, 거래 정정 화면(API는 있음).
- **영향·되돌리기:** 1번은 enum 이름, 7·8번은 새 마이그레이션, 나머지는 해당 유스케이스와 테스트만 바꾸면 된다.
- **관련 요구사항:** SPEC 6·9·13·14장, REST_API 2.2, DB 4·5·9장, ARCH 8·12장, AT-11~14, 30~43, 54~56, 63~67.
