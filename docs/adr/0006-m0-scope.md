# ADR 0006: M0 범위 결정

- **ID:** ADR-0006 (2026-12-22)
- **배경:** M0 계획에서 여섯 가지를 물었고, 답 없이 "계획대로 시작"으로 승인되어 권장안으로 진행했다. 바꾸고 싶으면 이 ADR을 고친다.
- **선택:**
  1. **admin 앱 골격을 M0에 포함.** ARCH 9장 M0 행은 core/worker/web 골격만 적지만 완료 기준 "전 서비스 기동"과 Compose 구성에 admin이 있다. 화면·로그인 없이 `/admin/**` 전부 거부만 한다.
  2. **M0 마이그레이션은 Spring Session·`BATCH_*`만.** `job_*`와 업무 테이블은 해당 마일스톤(M1·M2)에서 만든다.
  3. **호스팅 CI 설정 파일 없음.** CI 플랫폼이 정해지지 않아 `scripts/dev/verify.sh`를 단일 진입점으로 둔다.
  4. **Playwright는 M1부터.** M0에는 E2E로 볼 화면이 없다.
  5. **작업 브랜치.** 문서 최초 커밋은 `main`, M0 작업은 `m0-repository` 브랜치.
  6. **패키지 이름** `com.kharmine.{common,core,admin,worker}`. `MarketDataAdapter` 인터페이스와 값 타입은 순수 Java라 `common.domain.marketdata`에 둔다(구현은 `integrations`).
- **영향·되돌리기:** 모두 코드 이동·추가만으로 바꿀 수 있다.
- **관련 요구사항:** ARCH 6장·9장, admin ARCH 3장.
