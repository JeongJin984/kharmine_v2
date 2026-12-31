package com.kharmine.core.api.portfolio;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.marketdata.DailyCloseStore;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.marketdata.DailyClose;
import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.MarketClose;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * M9 수익률 그래프 인수 테스트: AT-129~132 (TEST 4장, SPEC 9장, ADR 0041).
 * 종가는 저장소에 직접 넣는다(받아 오는 쪽은 worker의 AT-128). 기대값은 손으로 계산했다.
 */
class PortfolioReturnsIT extends ApiIntegrationTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DailyCloseStore closes;

    @Autowired
    MarketDataStore marketData;

    @Autowired
    Ids ids;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        jdbc.sql("DELETE FROM daily_close").update();
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), SEOUL);
    }

    private void close(UUID instrument, LocalDate date, String price, String currency) {
        closes.upsert(instrument, DailyClose.closeOnly(date, new BigDecimal(price), Currency.getInstance(currency)),
                marketData.activeProvider(), clock.instant());
    }

    private void candle(UUID instrument, LocalDate date, String open, String high, String low, String close) {
        closes.upsert(instrument,
                new DailyClose(date, new BigDecimal(open), new BigDecimal(high), new BigDecimal(low),
                        new BigDecimal(close), Currency.getInstance("KRW")),
                marketData.activeProvider(), clock.instant());
    }

    private static Map<String, Object> on(LocalDate date, Map<String, Object> entry) {
        Map<String, Object> body = new LinkedHashMap<>(entry);
        body.put("tradeDate", date.toString());
        return body;
    }

    /** 입력 순서가 시각으로도 갈리도록 한 건마다 1초씩 보낸다. */
    private void record(ApiClient client, Map<String, Object> body) {
        LedgerFixture.recordOk(client, body);
        clock.advance(Duration.ofSeconds(1));
    }

    private static String createPortfolio(ApiClient client, String name) {
        ApiClient.Response response = client.send(
                "POST", "/portfolios", Map.of("name", name), Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("portfolioId").asString();
    }

    private static String slot(ApiClient client, String account, UUID instrument) {
        for (JsonNode slot : client.get("/asset-slots").data().path("items")) {
            boolean wanted = instrument == null
                    ? slot.path("kind").asString().equals("CASH") && slot.path("accountId").asString().equals(account)
                    : slot.path("instrumentId").asString().equals(instrument.toString());
            if (wanted) {
                return slot.path("assetSlotId").asString();
            }
        }
        throw new AssertionError("slot not found");
    }

    private static void allocate(ApiClient client, String portfolio, Map<String, Object> body) {
        ApiClient.Response response = client.send(
                "POST", "/portfolios/" + portfolio + "/allocations", body,
                Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
    }

    private static JsonNode returns(ApiClient client, String portfolio, String query) {
        ApiClient.Response response = client.get("/portfolios/" + portfolio + "/returns" + query);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response.data();
    }

    @Test
    @DisplayName("AT-129~132·134·135 담은 다음 거래일부터 점이 생기고, 매수·입출금은 수익률을 바꾸지 않으며 메모로만 남는다")
    void returnsFollowTheHoldingsOfThePreviousClose() {
        String email = verifiedUser();
        ApiClient alice = loggedIn(email);
        LocalDate d0 = today();
        LocalDate d1 = d0.plusDays(1);
        LocalDate d2 = d0.plusDays(2);
        marketData.applyFx(ids.next(),
                new FxResult.Item(Currency.getInstance("USD"), new BigDecimal("1400"), clock.instant()),
                marketData.activeProvider(), clock.instant());

        String account = LedgerFixture.createAccount(alice, "수익률 계좌");
        record(alice, on(d0, LedgerFixture.cashIn(account, "10000000")));
        record(alice, on(d0, LedgerFixture.buy(account, LedgerFixture.X, "10", "100")));
        record(alice, on(d0, LedgerFixture.buy(account, LedgerFixture.Y, "20", "200")));
        record(alice, on(d0, LedgerFixture.entry(account, "OPENING_POSITION", Map.of(
                "instrumentId", LedgerFixture.US.toString(), "currency", "USD", "quantity", "2"))));
        record(alice, on(d0, LedgerFixture.entry(account, "OPENING_POSITION", Map.of(
                "instrumentId", LedgerFixture.Z.toString(), "currency", "KRW", "quantity", "1"))));
        // 이 포트폴리오에 담지 않은 계좌의 거래는 메모에 나오지 않는다.
        String other = LedgerFixture.createAccount(alice, "다른 계좌");
        record(alice, on(d0, LedgerFixture.cashIn(other, "777")));

        String portfolio = createPortfolio(alice, "수익률");
        allocate(alice, portfolio, Map.of("assetSlotIds", List.of(
                slot(alice, account, LedgerFixture.X), slot(alice, account, LedgerFixture.US),
                slot(alice, account, LedgerFixture.Z), slot(alice, account, null))));
        // Y는 20주 가운데 5주만 담는다.
        allocate(alice, portfolio, Map.of("shares", List.of(
                Map.of("assetSlotId", slot(alice, account, LedgerFixture.Y), "quantity", "5"))));

        // 종가. Z는 아직 받지 못했다. Y는 d2에 휴장이다. 아주 먼 날짜의 값은 확정 전이라 나오면 안 된다.
        close(LedgerFixture.X, d0, "100", "KRW");
        candle(LedgerFixture.X, d1, "104", "120", "90", "110");
        close(LedgerFixture.X, d2, "121", "KRW");
        close(LedgerFixture.X, d0.plusDays(30), "999", "KRW");
        close(LedgerFixture.Y, d0, "200", "KRW");
        close(LedgerFixture.Y, d1, "200", "KRW");
        close(LedgerFixture.US, d0, "10", "USD");
        close(LedgerFixture.US, d1, "10", "USD");
        close(LedgerFixture.US, d2, "11", "USD");

        // 담은 날에는 아직 점이 없다(앞 날 끝에 담긴 것이 없었다).
        JsonNode sameDay = returns(alice, portfolio, "");
        assertThat(sameDay.path("points")).isEmpty();
        assertThat(sameDay.path("priceSource").isNull()).isTrue();

        // 다음 날: X를 5주 더 사고 돈을 넣고 뺀다.
        clock.advance(Duration.ofDays(1));
        alice = loggedIn(email);
        record(alice, on(d1, LedgerFixture.buy(account, LedgerFixture.X, "5", "110")));
        record(alice, on(d1, LedgerFixture.entry(account, "CASH_OUT", Map.of(
                "currency", "KRW", "cashAmount", "100000"))));
        record(alice, on(d1, LedgerFixture.cashIn(account, "5")));
        // 3주를 120원에 판다: 평균 단가 (10 × 100 + 5 × 110) / 15 = 103.33… 대비 확정 손익 +50.
        record(alice, on(d1, LedgerFixture.sell(account, LedgerFixture.X, "3", "120")));

        clock.advance(Duration.ofDays(4));
        alice = loggedIn(email);
        JsonNode daily = returns(alice, portfolio, "?interval=DAY&range=ONE_MONTH");

        assertThat(daily.path("interval").asString()).isEqualTo("DAY");
        assertThat(daily.path("range").asString()).isEqualTo("ONE_MONTH");
        assertThat(daily.path("to").asString()).isEqualTo(MarketClose.lastSettledDate(clock.instant()).toString());
        assertThat(daily.path("priceSource").asString()).isEqualTo("MOCK");
        // Z는 종가가 없고 US는 산 단가를 몰라(기초 보유) 매입가 기준 계산에서 빠진다. 0원으로 치지 않는다.
        assertThat(daily.path("excludedInstrumentCount").asInt()).isEqualTo(2);
        JsonNode points = daily.path("points");
        assertThat(points).hasSize(2);

        // d1: 앞 날 보유 X 10·Y 5·US 2. (1100 + 1000 + 28000) / (1000 + 1000 + 28000) = 1.003333 → 그날 산 5주는 없다.
        assertThat(points.get(0).path("date").asString()).isEqualTo(d1.toString());
        assertThat(points.get(0).path("periodStart").asString()).isEqualTo(d1.toString());
        assertThat(points.get(0).path("returnPct").asString()).isEqualTo("0.3333");
        assertThat(points.get(0).path("cumulativeReturnPct").asString()).isEqualTo("0.3333");
        // AT-134 캔들: X만 시가 104·고가 120·저가 90이고 나머지는 종가뿐이다(Y 200, US 10).
        // 시 (1040 + 1000 + 28000) / 30000 = 1.001333, 고 (1200 + 29000) / 30000 = 1.006667, 저 (900 + 29000) / 30000 = 0.996667
        assertThat(points.get(0).path("openPct").asString()).isEqualTo("0.1333");
        assertThat(points.get(0).path("highPct").asString()).isEqualTo("0.6667");
        assertThat(points.get(0).path("lowPct").asString()).isEqualTo("-0.3333");
        assertThat(daily.path("market").asString()).isEqualTo("ALL");
        // AT-136 매입가 기준(종합은 원화). 담은 날 d0부터 점이 있다: X 10주 @100·Y 5주 @200, 종가도 같아 0%.
        assertThat(daily.path("profitCurrency").asString()).isEqualTo("KRW");
        JsonNode own = daily.path("ownPoints");
        assertThat(own).hasSize(3);
        assertThat(own.get(0).path("date").asString()).isEqualTo(d0.toString());
        assertThat(own.get(0).path("returnPct").asString()).isEqualTo("0.0000");
        // d1: X 12주, 평균 103.33…(매입액 1240), 종가 110(1320). Y 1000 → 평가 손익 80 / 매입액 2240 = 3.5714%.
        // 판 3주의 확정 손익 50이 수익금에 남는다: 80 + 50 = 130.
        assertThat(own.get(1).path("returnPct").asString()).isEqualTo("3.5714");
        assertThat(own.get(1).path("returnChangePp").asString()).isEqualTo("3.5714");
        assertThat(new BigDecimal(own.get(1).path("unrealizedProfit").asString())).isEqualByComparingTo("80");
        assertThat(new BigDecimal(own.get(1).path("realizedProfit").asString())).isEqualByComparingTo("50");
        assertThat(new BigDecimal(own.get(1).path("profit").asString())).isEqualByComparingTo("130");
        assertThat(new BigDecimal(own.get(1).path("profitChange").asString())).isEqualByComparingTo("130");
        // d2: X 종가 121 → 평가 손익 212 / 2240 = 9.4643%, 수익금 262.
        assertThat(own.get(2).path("returnPct").asString()).isEqualTo("9.4643");
        assertThat(new BigDecimal(own.get(2).path("profit").asString())).isEqualByComparingTo("262");
        assertThat(new BigDecimal(own.get(2).path("profitChange").asString())).isEqualByComparingTo("132");
        // 메모는 그 날짜의 점에 붙는다.
        assertThat(own.get(0).path("events")).hasSize(3);
        assertThat(own.get(1).path("events")).hasSize(4);
        // 개요의 총 확정 손익도 같은 값이다.
        assertThat(new BigDecimal(alice.get("/portfolios/" + portfolio).data().path("realizedProfitKrw").asString()))
                .isEqualByComparingTo("50");

        // 메모: 첫 점에 담은 날과 그날의 거래 일곱 건 가운데 다섯 건, 나머지는 건수.
        JsonNode events = points.get(0).path("events");
        assertThat(events).hasSize(5);
        assertThat(points.get(0).path("moreEventCount").asInt()).isEqualTo(2);
        assertThat(events.get(0).path("type").asString()).isEqualTo("CASH_IN");
        assertThat(events.get(0).path("currency").asString()).isEqualTo("KRW");
        assertThat(new BigDecimal(events.get(0).path("amount").asString())).isEqualByComparingTo("10000000");
        assertThat(events.get(0).path("symbol").isNull()).isTrue();
        assertThat(events.get(1).path("type").asString()).isEqualTo("BUY");
        assertThat(events.get(1).path("symbol").asString()).isEqualTo("KHX");
        assertThat(new BigDecimal(events.get(1).path("quantity").asString())).isEqualByComparingTo("10");
        assertThat(events.get(1).path("amount").isNull()).isTrue();
        assertThat(events.get(3).path("tradeDate").asString()).isEqualTo(d1.toString());
        assertThat(events.get(4).path("type").asString()).isEqualTo("CASH_OUT");
        assertThat(points.get(1).path("events")).isEmpty();
        // 단가·계좌·금액은 매매 메모에 없다.
        assertThat(events.get(1).has("unitPrice")).isFalse();
        assertThat(events.get(1).has("accountId")).isFalse();

        // 주별·월별은 같은 구간의 곱이라 마지막 누적이 같다.
        for (String interval : List.of("WEEK", "MONTH")) {
            JsonNode grouped = returns(alice, portfolio, "?interval=" + interval).path("points");
            assertThat(grouped).isNotEmpty();
            assertThat(grouped.get(grouped.size() - 1).path("cumulativeReturnPct").asString()).isEqualTo("10.0358");
            assertThat(grouped.get(grouped.size() - 1).path("date").asString()).isEqualTo(d2.toString());
        }

        // AT-135 국장: 국내 종목(X·Y, Z는 종가 없음)만. d1 (1100 + 1000) / (1000 + 1000) = 1.05, d2 X 12주 (1452 + 1000) / (1320 + 1000) = 1.056897
        JsonNode korea = returns(alice, portfolio, "?market=KR&range=ONE_MONTH");
        assertThat(korea.path("market").asString()).isEqualTo("KR");
        assertThat(korea.path("points")).hasSize(2);
        assertThat(korea.path("points").get(0).path("returnPct").asString()).isEqualTo("5.0000");
        assertThat(korea.path("points").get(1).path("returnPct").asString()).isEqualTo("5.6897");
        assertThat(korea.path("excludedInstrumentCount").asInt()).isEqualTo(1);
        // 국장 메모에는 국내 종목의 매매만 있다(입출금은 종합에만).
        assertThat(korea.path("points").get(0).path("events")).hasSize(4)
                .allSatisfy(event -> assertThat(event.path("type").asString()).isIn("BUY", "SELL"));
        assertThat(korea.path("points").get(0).path("moreEventCount").asInt()).isZero();
        // 국장은 국내 장이 끝난 날까지다.
        assertThat(korea.path("to").asString())
                .isEqualTo(MarketClose.lastSettledDate("XKRX", clock.instant()).toString());

        // 미장: 미국 종목(US 2주)만. d1 변화 없음, d2 11 / 10 = +10%. 기초 보유라 메모가 없다.
        JsonNode us = returns(alice, portfolio, "?market=US&range=ONE_MONTH");
        assertThat(us.path("points")).hasSize(2);
        assertThat(us.path("points").get(0).path("returnPct").asString()).isEqualTo("0.0000");
        assertThat(us.path("points").get(1).path("cumulativeReturnPct").asString()).isEqualTo("10.0000");
        assertThat(us.path("points").get(0).path("events")).isEmpty();
        // 미장 수익금은 달러다. 이 종목은 산 단가를 몰라 매입가 기준 점이 없고, 뺀 종목으로 센다.
        assertThat(us.path("profitCurrency").asString()).isEqualTo("USD");
        assertThat(us.path("ownPoints")).isEmpty();
        assertThat(us.path("excludedInstrumentCount").asInt()).isEqualTo(1);
        assertThat(korea.path("profitCurrency").asString()).isEqualTo("KRW");
        assertThat(new BigDecimal(korea.path("ownPoints").get(2).path("profit").asString())).isEqualByComparingTo("262");
        assertThat(alice.get("/portfolios/" + portfolio + "/returns?market=JP").status()).isEqualTo(400);

        // 남의 포트폴리오는 없는 것과 같다. 모르는 값은 거절한다.
        ApiClient bob = loggedIn(verifiedUser());
        assertThat(bob.get("/portfolios/" + portfolio + "/returns").status()).isEqualTo(404);
        assertThat(alice.get("/portfolios/" + portfolio + "/returns?interval=HOUR").status()).isEqualTo(400);
        assertThat(browser().get("/portfolios/" + portfolio + "/returns").status()).isEqualTo(401);
    }

    @Test
    @DisplayName("AT-130 종가를 하나도 받지 못한 포트폴리오는 빈 그래프다")
    void noClosesMeansNoPoints() {
        String email = verifiedUser();
        ApiClient alice = loggedIn(email);
        LocalDate d0 = today();
        String account = LedgerFixture.createAccount(alice, "빈 그래프");
        record(alice, on(d0, LedgerFixture.entry(account, "OPENING_POSITION", Map.of(
                "instrumentId", LedgerFixture.Z.toString(), "currency", "KRW", "quantity", "1"))));
        String portfolio = createPortfolio(alice, "종가 없음");
        allocate(alice, portfolio, Map.of("assetSlotIds", List.of(slot(alice, account, LedgerFixture.Z))));

        clock.advance(Duration.ofDays(5));
        JsonNode data = returns(loggedIn(email), portfolio, "?range=ALL");
        assertThat(data.path("points")).isEmpty();
        assertThat(data.path("priceSource").isNull()).isTrue();
        assertThat(data.path("excludedInstrumentCount").asInt()).isZero();
    }
}
