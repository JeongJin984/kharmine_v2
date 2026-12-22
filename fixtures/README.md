# fixtures

모의 시세 fixture는 worker 이미지에 함께 들어가야 해서 저장소 루트가 아니라
`backend/common/src/main/resources/mock-market-data/fixture.json`에 둔다(ADR 0010).

- 가상 종목 X(`KHX`)·Y(`KHY`)·Z(`KHZ`)와 USD 종목(`KHUS`), 환율 USD = 1,400 KRW. 실제 가격이 아니다.
- 사용자 A의 거래(TEST 3장)는 `DemoLedgerSeeder`가 원장 유스케이스로 입력한다.
- 기대값은 테스트 코드에 있다: `AssetValuationTest`, `LedgerMathTest`, `MarketDataAcceptanceIT`.
