# features

화면 기능은 마일스톤마다 아래 폴더로 추가한다 (ARCH 6장).

`auth`, `accounts`, `transactions`, `assets`, `market-data`, `portfolios`, `reports`, `community`, `settings`

- 서버 계산값만 표시한다. 금액·비중을 프런트에서 계산하지 않는다(초안 입력 검증 제외).
- API 호출은 `src/api/client.ts`의 `apiFetch`를 쓴다.
