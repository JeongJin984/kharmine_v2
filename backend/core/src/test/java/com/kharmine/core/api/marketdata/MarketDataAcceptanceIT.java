package com.kharmine.core.api.marketdata;

import static com.kharmine.core.support.LedgerFixture.US;
import static com.kharmine.core.support.LedgerFixture.X;
import static com.kharmine.core.support.LedgerFixture.Y;
import static com.kharmine.core.support.LedgerFixture.Z;
import static com.kharmine.core.support.LedgerFixture.buy;
import static com.kharmine.core.support.LedgerFixture.cashIn;
import static com.kharmine.core.support.LedgerFixture.createAccount;
import static com.kharmine.core.support.LedgerFixture.recordOk;
import static com.kharmine.core.support.LedgerFixture.sell;
import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter.Scenario;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import com.kharmine.core.support.TestWorker;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * M2 자산·시세 인수 테스트: AT-11, 13, 14, 37, 39, 55, 56, 63~67 (TEST 4장).
 * worker가 하는 일은 {@link TestWorker}가 대신한다. 시세는 모의(MOCK) fixture다.
 */
class MarketDataAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JobQueue queue;

    @Autowired
    MarketDataStore marketData;

    @Autowired
    Ids ids;

    @Autowired
    ApplicationContext context;

    @Autowired
    com.kharmine.common.application.portfolio.PortfolioEvaluator evaluator;

    @Autowired
    com.kharmine.common.application.portfolio.RecalculationRequests recalculations;

    @Autowired
    com.kharmine.common.application.community.BadgeService badges;

    TestWorker worker;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        // 다른 테스트가 남긴 대기 작업과 가격 캐시가 섞이지 않게 한다(가격은 전 사용자가 공유한다).
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("DELETE FROM price_fetch_inflight").update();
        jdbc.sql("DELETE FROM price_current").update();
        jdbc.sql("DELETE FROM fx_current").update();
        // 다른 테스트의 포트폴리오가 같은 종목을 갖고 있으면 시세 갱신 뒤 재계산 작업이 섞인다.
        jdbc.sql("UPDATE portfolio_allocation SET valid_to = valid_from WHERE valid_to IS NULL").update();
        // 라벨 공개를 켠 다른 테스트의 사용자가 있으면 시세 갱신 뒤 라벨 재계산 작업이 섞인다.
        jdbc.sql("UPDATE badge_preference SET enabled = FALSE").update();
        worker = new TestWorker(queue, marketData, ids, clock, evaluator, recalculations, badges);
    }

    private static Map<String, Object> refreshBody(String scope, String trigger) {
        return Map.of("scope", scope, "trigger", trigger);
    }

    private String refresh(ApiClient client, String trigger) {
        ApiClient.Response response = client.post("/market-data/refreshes", refreshBody("ASSETS", trigger));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(202);
        return response.data().path("refreshId").asString();
    }

    private static Map<String, JsonNode> assetsByKey(ApiClient client, String query) {
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        for (JsonNode item : client.get("/assets" + query).data().path("items")) {
            String key = item.path("kind").asString().equals("CASH")
                    ? item.path("accountName").asString() + ":" + item.path("currency").asString()
                    : item.path("instrumentId").asString();
            rows.put(key, item);
        }
        return rows;
    }

    private static void assertDecimal(JsonNode node, String expected) {
        assertThat(node.isString()).as("Decimal은 문자열이어야 한다: %s", node).isTrue();
        assertThat(new BigDecimal(node.asString())).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("AT-86 보유하지 않은 종목의 현재가: 요청은 접수만, 조회는 저장된 값만, 1분 20회")
    void at86_quoteOfAnInstrumentThatIsNotHeld() {
        ApiClient alice = loggedIn(verifiedUser());
        ApiClient.Response before = alice.get("/instruments/" + X + "/quote");
        assertThat(before.status()).isEqualTo(200);
        assertThat(before.data().path("price").isNull()).isTrue();
        assertThat(before.data().path("freshness").asString()).isEqualTo("MISSING");

        Map<String, Object> body = Map.of("scope", "INSTRUMENT", "targetId", X.toString(), "trigger", "PAGE_OPEN");
        assertThat(alice.post("/market-data/refreshes", body).status()).isEqualTo(202);
        worker.drain();
        JsonNode quote = alice.get("/instruments/" + X + "/quote").data();
        assertDecimal(quote.path("price"), "50000");
        assertThat(quote.path("currency").asString()).isEqualTo("KRW");
        assertThat(quote.path("freshness").asString()).isEqualTo("FRESH");
        assertThat(quote.path("priceSource").asString()).isEqualTo("MOCK");

        String unknown = UUID.randomUUID().toString();
        assertThat(alice.get("/instruments/" + unknown + "/quote").status()).isEqualTo(404);
        assertThat(alice.post("/market-data/refreshes",
                Map.of("scope", "INSTRUMENT", "targetId", unknown, "trigger", "PAGE_OPEN")).status()).isEqualTo(404);
        assertThat(alice.post("/market-data/refreshes",
                Map.of("scope", "INSTRUMENT", "trigger", "PAGE_OPEN")).status()).isEqualTo(400);
        assertThat(browser().get("/instruments/" + X + "/quote").status()).isEqualTo(401);
        for (int i = 1; i < 20; i++) {
            assertThat(alice.post("/market-data/refreshes", body).status()).isEqualTo(202);
        }
        assertThat(alice.post("/market-data/refreshes", body).status()).isEqualTo(429);
    }

    @Test
    @DisplayName("다 판 종목은 시세가 없어도 합계를 계산 불가로 만들지 않고, 항목은 API에 남는다")
    void soldOutInstrumentDoesNotAffectTheTotal() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "계좌1");
        recordOk(alice, cashIn(account, "1000000"));
        recordOk(alice, buy(account, X, "10", "50000"));
        assertThat(alice.get("/assets?accountId=" + account).data()
                .path("filteredSubtotal").path("calculationStatus").asString()).isEqualTo("INCOMPLETE");
        recordOk(alice, sell(account, X, "10", "50000"));

        JsonNode data = alice.get("/assets?accountId=" + account).data();
        assertDecimal(assetsByKey(alice, "").get(X.toString()).path("quantity"), "0");
        for (String summary : new String[] {"filteredSubtotal", "unfilteredSummary"}) {
            assertDecimal(data.path(summary).path("totalValueKrw"), "1000000");
            assertThat(data.path(summary).path("calculationStatus").asString()).isEqualTo("COMPLETE");
            assertThat(data.path(summary).path("freshness").asString()).isEqualTo("FRESH");
        }
    }

    @Test
    @DisplayName("AT-11·13 계좌 2개 통합 조회, 필터 합계와 전체 합계 구분")
    void at11_at13_combinedAssetsAndFilteredVersusUnfilteredTotals() {
        ApiClient alice = loggedIn(verifiedUser());
        String[] accounts = LedgerFixture.userALedger(alice);
        refresh(alice, "PAGE_OPEN");
        worker.drain();

        ApiClient.Response all = alice.get("/assets");
        assertThat(all.status()).isEqualTo(200);
        Map<String, JsonNode> rows = assetsByKey(alice, "");
        // 계좌1의 현금은 0이어도 슬롯으로 보인다: X, Z, 계좌1 현금, Y, 계좌2 현금.
        assertThat(rows).hasSize(5);
        assertDecimal(rows.get(X.toString()).path("valueKrw"), "4500000");
        assertDecimal(rows.get(Z.toString()).path("valueKrw"), "2000000");
        assertDecimal(rows.get(Y.toString()).path("valueKrw"), "2500000");
        assertDecimal(rows.get("계좌2:KRW").path("valueKrw"), "1000000");
        assertDecimal(rows.get("계좌1:KRW").path("valueKrw"), "0");
        assertDecimal(rows.get(X.toString()).path("price"), "50000");
        assertThat(rows.get(X.toString()).path("priceSource").asString()).isEqualTo("MOCK");
        assertThat(rows.get(X.toString()).path("freshness").asString()).isEqualTo("FRESH");
        assertThat(rows.get(X.toString()).path("accountName").asString()).isEqualTo("계좌1");

        JsonNode total = all.data().path("unfilteredSummary");
        assertDecimal(total.path("totalValueKrw"), "10000000");
        assertThat(total.path("calculationStatus").asString()).isEqualTo("COMPLETE");
        assertThat(total.path("priceSource").asString()).isEqualTo("MOCK");
        assertThat(all.data().path("filteredSubtotal")).isEqualTo(total);

        // 계좌1만 보면 소계는 6,500,000이고, 전체 합계는 그대로 10,000,000이다(필터가 분모를 바꾸지 않는다).
        ApiClient.Response filtered = alice.get("/assets?accountId=" + accounts[0]);
        assertThat(filtered.data().path("items")).hasSize(3);
        assertDecimal(filtered.data().path("filteredSubtotal").path("totalValueKrw"), "6500000");
        assertDecimal(filtered.data().path("unfilteredSummary").path("totalValueKrw"), "10000000");
        assertThat(alice.get("/assets?currency=USD").data().path("items")).isEmpty();
        assertThat(alice.get("/assets?market=XKRX").data().path("items")).hasSize(3);
        assertThat(alice.get("/assets?instrumentId=" + Y).data().path("items")).hasSize(1);
        // 남의 계좌 ID로 걸러도 남의 자산은 나오지 않는다.
        ApiClient bob = loggedIn(verifiedUser());
        assertThat(bob.get("/assets?accountId=" + accounts[0]).data().path("items")).isEmpty();
        assertThat(bob.get("/assets").data().path("unfilteredSummary").path("calculationStatus").asString())
                .isEqualTo("ZERO_VALUE");
    }

    @Test
    @DisplayName("AT-14 종목별 합산 = 계좌별로 펼친 합")
    void at14_instrumentViewEqualsTheSumOfItsAccounts() {
        ApiClient alice = loggedIn(verifiedUser());
        String[] accounts = LedgerFixture.userALedger(alice);
        recordOk(alice, buy(accounts[1], X, "10", "50000"));
        refresh(alice, "PAGE_OPEN");
        worker.drain();

        JsonNode instruments = alice.get("/assets?view=INSTRUMENT").data().path("instruments");
        JsonNode x = null;
        for (JsonNode group : instruments) {
            if (X.toString().equals(group.path("instrumentId").asString(""))) {
                x = group;
            }
        }
        assertThat(x).isNotNull();
        assertDecimal(x.path("quantity"), "100");
        assertDecimal(x.path("valuation").path("totalValueKrw"), "5000000");
        assertThat(x.path("accounts")).hasSize(2);
        BigDecimal quantity = BigDecimal.ZERO;
        BigDecimal value = BigDecimal.ZERO;
        for (JsonNode account : x.path("accounts")) {
            quantity = quantity.add(new BigDecimal(account.path("quantity").asString()));
            value = value.add(new BigDecimal(account.path("valueKrw").asString()));
        }
        assertThat(quantity).isEqualByComparingTo(x.path("quantity").asString());
        assertThat(value).isEqualByComparingTo(x.path("valuation").path("totalValueKrw").asString());
        // 두 보기의 전체 합계는 같다.
        assertThat(alice.get("/assets?view=INSTRUMENT").data().path("unfilteredSummary"))
                .isEqualTo(alice.get("/assets?view=ACCOUNT").data().path("unfilteredSummary"));
        assertThat(alice.get("/assets?view=OTHER").status()).isEqualTo(400);
    }

    @Test
    @DisplayName("AT-56 예전에 저장된 음수 현금은 UNSUPPORTED")
    void at56_negativeCashIsUnsupported() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "마이너스");
        recordOk(alice, cashIn(account, "100000"));
        recordOk(alice, buy(account, X, "2", "50000"));
        // 이제는 저장할 수 없으므로(ADR 0021) 막기 전의 보유를 흉내 낸다.
        jdbc.sql("UPDATE holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id SET h.quantity = -100000 "
                        + "WHERE s.kind = 'CASH' AND s.account_id = ?")
                .param(com.kharmine.common.domain.id.UuidV7.toBytes(UUID.fromString(account)))
                .update();
        refresh(alice, "PAGE_OPEN");
        worker.drain();

        Map<String, JsonNode> rows = assetsByKey(alice, "");
        assertThat(rows.get("마이너스:KRW").path("calculationStatus").asString()).isEqualTo("UNSUPPORTED");
        assertThat(rows.get("마이너스:KRW").path("valueKrw").isNull()).isTrue();
        assertDecimal(rows.get("마이너스:KRW").path("quantity"), "-100000");
        JsonNode summary = alice.get("/assets").data().path("unfilteredSummary");
        assertThat(summary.path("calculationStatus").asString()).isEqualTo("UNSUPPORTED");
        assertThat(summary.path("totalValueKrw").isNull()).isTrue();
        assertDecimal(summary.path("knownValueKrw"), "100000");
    }

    @Test
    @DisplayName("AT-63 화면 열기 → 202로 접수만, GET 조회는 제공자 호출 0회")
    void at63_refreshIsOnlyAcceptedAndReadsNeverCallTheProvider() {
        ApiClient alice = loggedIn(verifiedUser());
        String[] accounts = LedgerFixture.userALedger(alice);

        ApiClient.Response accepted = alice.post("/market-data/refreshes", refreshBody("DASHBOARD", "PAGE_OPEN"));
        assertThat(accepted.status()).isEqualTo(202);
        String refreshId = accepted.data().path("refreshId").asString();
        assertThat(accepted.headers().firstValue("Location")).hasValue("/api/v1/market-data/refreshes/" + refreshId);
        assertThat(accepted.data().path("status").asString()).isEqualTo("QUEUED");

        // api 프로세스에는 제공자 어댑터가 아예 없다.
        assertThat(context.getBeansOfType(MarketDataAdapter.class)).isEmpty();
        // 조회를 아무리 해도 제공자는 불리지 않는다. 가격이 아직 없으므로 0원이 아니라 "값 없음"이다.
        alice.get("/assets");
        alice.get("/assets?view=INSTRUMENT");
        alice.get("/accounts/" + accounts[0]);
        alice.get("/market-data/status");
        alice.get("/market-data/refreshes/" + refreshId);
        alice.get("/asset-slots");
        assertThat(worker.adapter.priceCalls()).isEmpty();
        JsonNode before = alice.get("/assets").data().path("unfilteredSummary");
        assertThat(before.path("totalValueKrw").isNull()).isTrue();
        assertThat(before.path("calculationStatus").asString()).isEqualTo("INCOMPLETE");
        assertDecimal(before.path("knownValueKrw"), "1000000");
        assertThat(before.path("freshness").asString()).isEqualTo("MISSING");
        assertThat(alice.get("/market-data/status").data().path("priceSource").asString()).isEqualTo("MOCK");

        assertThat(worker.drain()).isEqualTo(1);

        assertThat(worker.adapter.priceCalls()).hasSize(1);
        JsonNode done = alice.get("/market-data/refreshes/" + refreshId).data();
        assertThat(done.path("status").asString()).isEqualTo("DONE");
        assertThat(done.path("updatedCount").asInt()).isEqualTo(3);
        assertThat(done.path("failedCount").asInt()).isZero();
        assertDecimal(alice.get("/assets").data().path("unfilteredSummary").path("totalValueKrw"), "10000000");
        JsonNode status = alice.get("/market-data/status").data();
        assertThat(status.path("freshness").asString()).isEqualTo("FRESH");
        assertThat(status.path("lastUpdatedAt").asString()).isNotBlank();
        // 제공자 이름·키는 응답에 없다.
        assertThat(alice.get("/market-data/status").body().toString()).doesNotContainIgnoringCase("LS_SEC")
                .doesNotContainIgnoringCase("appkey").doesNotContainIgnoringCase("secret");

        // 남의 갱신 요청은 볼 수 없다.
        ApiClient bob = loggedIn(verifiedUser());
        assertThat(bob.get("/market-data/refreshes/" + refreshId).status()).isEqualTo(404);
        assertThat(bob.get("/me/jobs/" + refreshId).status()).isEqualTo(404);
        assertThat(alice.get("/me/jobs/" + refreshId).data().path("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(bob.post("/market-data/refreshes",
                                Map.of("scope", "ACCOUNT", "targetId", accounts[0], "trigger", "PAGE_OPEN"))
                        .status())
                .isEqualTo(404);
    }

    @Test
    @DisplayName("AT-64 60초 안 재요청은 제공자를 다시 부르지 않는다")
    void at64_requestsWithinTheCacheWindowDoNotCallTheProviderAgain() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);
        refresh(alice, "PAGE_OPEN");
        worker.drain();
        assertThat(worker.adapter.priceCalls()).hasSize(1);

        // 화면 열기 합치기 창(10초)은 지났지만 캐시(60초) 안이다.
        clock.advance(Duration.ofSeconds(20));
        String second = refresh(alice, "PAGE_OPEN");
        worker.drain();

        assertThat(worker.adapter.priceCalls()).hasSize(1);
        JsonNode result = alice.get("/market-data/refreshes/" + second).data();
        assertThat(result.path("status").asString()).isEqualTo("DONE");
        assertThat(result.path("skippedCount").asInt()).isEqualTo(3);
        assertThat(result.path("updatedCount").asInt()).isZero();

        // 60초가 지나면 다시 받는다.
        clock.advance(Duration.ofSeconds(45));
        refresh(alice, "PAGE_OPEN");
        worker.drain();
        assertThat(worker.adapter.priceCalls()).hasSize(2);
    }

    @Test
    @DisplayName("AT-65 두 사용자가 같은 종목을 동시에 갱신해도 제공자 호출은 1회")
    void at65_twoUsersRefreshingTheSameInstrumentCallTheProviderOnce() throws Exception {
        ApiClient alice = loggedIn(verifiedUser());
        ApiClient bob = loggedIn(verifiedUser());
        for (ApiClient client : new ApiClient[] {alice, bob}) {
            String account = createAccount(client, "공유 종목");
            recordOk(client, cashIn(account, "1000000"));
            recordOk(client, buy(account, X, "1", "50000"));
        }
        String aliceRefresh = refresh(alice, "PAGE_OPEN");
        String bobRefresh = refresh(bob, "PAGE_OPEN");

        // 워커 스레드 두 개가 같은 순간에 각각 하나씩 처리한다.
        worker.adapter.use(Scenario.SLOW_RESPONSE);
        worker.adapter.slowDelay(Duration.ofMillis(400));
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> runAfter(start, worker.runner("worker-1")));
            Future<Boolean> second = pool.submit(() -> runAfter(start, worker.runner("worker-2")));
            start.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        long callsForX = worker.adapter.priceCalls().stream()
                .filter(call -> call.stream().anyMatch(ref -> ref.instrumentId().equals(X)))
                .count();
        assertThat(callsForX).isEqualTo(1);
        assertThat(alice.get("/market-data/refreshes/" + aliceRefresh).data().path("status").asString())
                .isEqualTo("DONE");
        assertThat(bob.get("/market-data/refreshes/" + bobRefresh).data().path("status").asString())
                .isEqualTo("DONE");
        // 둘 다 같은 가격을 본다.
        assertDecimal(assetsByKey(alice, "").get(X.toString()).path("valueKrw"), "50000");
        assertDecimal(assetsByKey(bob, "").get(X.toString()).path("valueKrw"), "50000");
    }

    private static boolean runAfter(CountDownLatch start, LightweightTaskRunner runner) throws InterruptedException {
        start.await();
        return runner.runNext();
    }

    @Test
    @DisplayName("AT-66 화면을 연 뒤 자산이 늘었으면 10초 안이라도 새 요청으로 그 종목의 시세를 받는다")
    void at66_pageOpenIsNotMergedWhenEarlierRequestLacksAnInstrument() {
        ApiClient alice = loggedIn(verifiedUser());
        String empty = refresh(alice, "PAGE_OPEN");
        LedgerFixture.userALedger(alice);

        String withAssets = refresh(alice, "PAGE_OPEN");
        assertThat(withAssets).isNotEqualTo(empty);
        assertThat(refresh(alice, "PAGE_OPEN")).isEqualTo(withAssets);

        worker.drain();
        assertDecimal(assetsByKey(alice, "").get(X.toString()).path("valueKrw"), "4500000");
    }

    @Test
    @DisplayName("AT-66 갱신 버튼은 30초 안에 다시 누르면 429, 화면 열기는 10초 안이면 합쳐진다")
    void at66_refreshButtonCooldownAndPageOpenMerging() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);

        String first = refresh(alice, "BUTTON");
        ApiClient.Response tooSoon = alice.post("/market-data/refreshes", refreshBody("ASSETS", "BUTTON"));
        assertThat(tooSoon.status()).isEqualTo(429);
        assertThat(tooSoon.errorCode()).isEqualTo("RATE_LIMITED");
        assertThat(Long.parseLong(tooSoon.headers().firstValue("Retry-After").orElseThrow())).isBetween(1L, 30L);
        // 다른 화면의 버튼도 같은 사용자면 막힌다. 다른 사용자는 영향이 없다.
        assertThat(alice.post("/market-data/refreshes", refreshBody("DASHBOARD", "BUTTON")).status()).isEqualTo(429);
        assertThat(loggedIn(verifiedUser()).post("/market-data/refreshes", refreshBody("ASSETS", "BUTTON")).status())
                .isEqualTo(202);

        clock.advance(Duration.ofSeconds(31));
        assertThat(refresh(alice, "BUTTON")).isNotEqualTo(first);

        // 같은 범위의 화면 열기는 10초 안이면 같은 요청으로 합쳐지고, 범위가 다르면 따로다.
        String opened = refresh(alice, "PAGE_OPEN");
        assertThat(refresh(alice, "PAGE_OPEN")).isEqualTo(opened);
        ApiClient.Response dashboard = alice.post("/market-data/refreshes", refreshBody("DASHBOARD", "PAGE_OPEN"));
        assertThat(dashboard.data().path("refreshId").asString()).isNotEqualTo(opened);
        clock.advance(Duration.ofSeconds(11));
        assertThat(refresh(alice, "PAGE_OPEN")).isNotEqualTo(opened);

        // 입력 검증.
        assertThat(alice.post("/market-data/refreshes", Map.of("scope", "ASSETS", "trigger", "SCHEDULE")).status())
                .isEqualTo(400);
        assertThat(alice.post("/market-data/refreshes", Map.of("scope", "ACCOUNT", "trigger", "PAGE_OPEN")).status())
                .isEqualTo(400);
        assertThat(alice.post("/market-data/refreshes", Map.of("trigger", "PAGE_OPEN")).status()).isEqualTo(400);
        assertThat(browser().post("/market-data/refreshes", refreshBody("ASSETS", "PAGE_OPEN")).status())
                .isEqualTo(401);
    }

    @Test
    @DisplayName("AT-37·67 일부 종목 실패 → 그 종목만 마지막 가격 + STALE (0원 아님)")
    void at37_at67_failedInstrumentKeepsItsLastPriceAndIsStale() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);
        refresh(alice, "PAGE_OPEN");
        worker.drain();

        clock.advance(Duration.ofSeconds(61));
        worker.adapter.use(Scenario.PARTIAL_PRICES);
        String second = refresh(alice, "BUTTON");
        worker.drain();

        JsonNode result = alice.get("/market-data/refreshes/" + second).data();
        assertThat(result.path("status").asString()).isEqualTo("PARTIAL");
        assertThat(result.path("updatedCount").asInt()).isEqualTo(2);
        assertThat(result.path("failedCount").asInt()).isEqualTo(1);

        Map<String, JsonNode> rows = assetsByKey(alice, "");
        // Y는 실패했지만 0원이 아니라 마지막 가격으로 계산되고 STALE로 표시된다.
        assertDecimal(rows.get(Y.toString()).path("valueKrw"), "2500000");
        assertThat(rows.get(Y.toString()).path("freshness").asString()).isEqualTo("STALE");
        assertThat(rows.get(Y.toString()).path("calculationStatus").asString()).isEqualTo("COMPLETE");
        // 나머지 종목은 영향이 없다.
        assertThat(rows.get(X.toString()).path("freshness").asString()).isEqualTo("FRESH");
        assertThat(rows.get(Z.toString()).path("freshness").asString()).isEqualTo("FRESH");
        JsonNode summary = alice.get("/assets").data().path("unfilteredSummary");
        assertDecimal(summary.path("totalValueKrw"), "10000000");
        assertThat(summary.path("freshness").asString()).isEqualTo("STALE");
        assertThat(alice.get("/market-data/status").data().path("freshness").asString()).isEqualTo("STALE");

        // 다시 성공하면 FRESH로 돌아온다.
        clock.advance(Duration.ofSeconds(61));
        worker.adapter.use(Scenario.NORMAL);
        refresh(alice, "BUTTON");
        worker.drain();
        assertThat(assetsByKey(alice, "").get(Y.toString()).path("freshness").asString()).isEqualTo("FRESH");
    }

    @Test
    @DisplayName("AT-37 처음부터 가격이 없는 종목은 0원이 아니라 값 없음, 총액도 없음")
    void at37_instrumentThatNeverHadAPriceMakesTheTotalUnknown() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);
        worker.adapter.use(Scenario.PARTIAL_PRICES);
        refresh(alice, "PAGE_OPEN");
        worker.drain();

        Map<String, JsonNode> rows = assetsByKey(alice, "");
        assertThat(rows.get(Y.toString()).path("valueKrw").isNull()).isTrue();
        assertThat(rows.get(Y.toString()).path("price").isNull()).isTrue();
        assertThat(rows.get(Y.toString()).path("calculationStatus").asString()).isEqualTo("INCOMPLETE");
        assertThat(rows.get(Y.toString()).path("freshness").asString()).isEqualTo("MISSING");
        JsonNode summary = alice.get("/assets").data().path("unfilteredSummary");
        assertThat(summary.path("totalValueKrw").isNull()).isTrue();
        assertDecimal(summary.path("knownValueKrw"), "7500000");
        assertThat(summary.path("unknownAssetSlotIds")).hasSize(1);
        assertThat(summary.path("unknownAssetSlotIds").get(0).asString())
                .isEqualTo(rows.get(Y.toString()).path("assetSlotId").asString());
    }

    @Test
    @DisplayName("AT-67 한도 초과·timeout은 기다렸다가 다시 처리, 키 만료는 재시도 없이 실패")
    void at67_rateLimitAndTimeoutAreRetriedAfterWaitingButExpiredKeyIsNot() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);

        worker.adapter.use(Scenario.RATE_LIMIT_ONCE);
        String limited = refresh(alice, "PAGE_OPEN");
        worker.drain();
        assertThat(alice.get("/market-data/refreshes/" + limited).data().path("status").asString()).isEqualTo("DONE");
        // 제공자가 알려 준 2초를 기다린 뒤 다시 불렀다.
        assertThat(worker.slept).contains(Duration.ofSeconds(2));
        assertThat(worker.adapter.priceCalls()).hasSize(2);
        assertDecimal(alice.get("/assets").data().path("unfilteredSummary").path("totalValueKrw"), "10000000");

        clock.advance(Duration.ofSeconds(61));
        worker.adapter.resetRecording();
        worker.slept.clear();
        worker.adapter.use(Scenario.TIMEOUT_ONCE);
        String timedOut = refresh(alice, "BUTTON");
        worker.drain();
        assertThat(alice.get("/market-data/refreshes/" + timedOut).data().path("status").asString()).isEqualTo("DONE");
        assertThat(worker.adapter.priceCalls()).hasSize(2);
        // 첫 재시도는 1초(+최대 20%) 뒤다.
        assertThat(worker.slept).anySatisfy(d -> assertThat(d.toMillis()).isBetween(1000L, 1200L));

        clock.advance(Duration.ofSeconds(61));
        worker.adapter.resetRecording();
        worker.adapter.use(Scenario.AUTH_EXPIRED);
        String expired = refresh(alice, "BUTTON");
        worker.drain();
        JsonNode failed = alice.get("/market-data/refreshes/" + expired).data();
        assertThat(failed.path("status").asString()).isEqualTo("FAILED");
        assertThat(failed.path("updatedCount").asInt()).isZero();
        assertThat(worker.adapter.priceCalls()).hasSize(1);
        // 실패해도 마지막 가격은 그대로다.
        JsonNode summary = alice.get("/assets").data().path("unfilteredSummary");
        assertDecimal(summary.path("totalValueKrw"), "10000000");
        assertThat(summary.path("freshness").asString()).isEqualTo("STALE");
    }

    @Test
    @DisplayName("AT-39 오래된 시세 작업의 결과는 최신 가격을 덮지 못한다")
    void at39_olderResultDoesNotOverwriteANewerPrice() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);
        refresh(alice, "PAGE_OPEN");
        worker.drain();
        Instant current = clock.instant();
        MarketDataStore.ProviderRef provider = marketData.activeProvider();

        // 먼저 시작했지만 늦게 끝난 작업: 기준시각이 더 옛날인 가격을 뒤늦게 반영하려 한다.
        boolean advanced = marketData.applyPrice(
                ids.next(),
                new PriceResult.Item(X, new BigDecimal("1"), Currency.getInstance("KRW"), PriceType.LAST,
                        current.minusSeconds(3600)),
                provider,
                clock.instant());

        assertThat(advanced).isFalse();
        assertDecimal(assetsByKey(alice, "").get(X.toString()).path("price"), "50000");
        // 스냅샷 자체는 이력으로 남는다.
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_snapshot WHERE instrument_id = ? AND price = 1")
                        .param(com.kharmine.common.domain.id.UuidV7.toBytes(X))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        // 기준시각이 더 새로운 가격은 반영된다.
        clock.advance(Duration.ofSeconds(5));
        assertThat(marketData.applyPrice(
                        ids.next(),
                        new PriceResult.Item(X, new BigDecimal("51000"), Currency.getInstance("KRW"), PriceType.LAST,
                                clock.instant()),
                        provider,
                        clock.instant()))
                .isTrue();
        assertDecimal(assetsByKey(alice, "").get(X.toString()).path("price"), "51000");
    }

    @Test
    @DisplayName("AT-55 시세 제공자 요청에 사용자 정보가 없다")
    void at55_providerRequestsCarryNoUserInformation() {
        String email = verifiedUser();
        ApiClient alice = loggedIn(email);
        String[] accounts = LedgerFixture.userALedger(alice);
        String account3 = createAccount(alice, "달러 계좌");
        Map<String, Object> dollars = new LinkedHashMap<>(cashIn(account3, "1000"));
        dollars.put("currency", "USD");
        recordOk(alice, dollars);
        recordOk(alice, buy(account3, US, "10", "100"));
        String userId = alice.get("/me").data().path("id").asString();
        String refreshId = refresh(alice, "PAGE_OPEN");
        worker.drain();

        assertThat(worker.adapter.priceCalls()).isNotEmpty();
        Set<String> allowed = Set.of(X.toString(), Y.toString(), Z.toString(), US.toString());
        Map<String, Integer> seen = new HashMap<>();
        for (Set<InstrumentRef> call : worker.adapter.priceCalls()) {
            for (InstrumentRef ref : call) {
                // 보낸 것은 종목 식별자뿐이다(내부 종목 ID, 제공자 코드, 시장, 종목 코드).
                assertThat(allowed).contains(ref.instrumentId().toString());
                assertThat(ref.providerInstrumentId()).startsWith("MOCK:");
                String sent = ref.toString();
                assertThat(sent).doesNotContain(userId).doesNotContain(email);
                for (String account : new String[] {accounts[0], accounts[1], account3}) {
                    assertThat(sent).doesNotContain(account);
                }
                seen.merge(ref.symbol(), 1, Integer::sum);
            }
        }
        assertThat(seen.keySet()).containsExactlyInAnyOrder("KHX", "KHY", "KHZ", "KHUS");
        assertThat(worker.adapter.fxCalls()).containsExactly(Set.of(Currency.getInstance("USD")));
        // 작업 파라미터에도 사용자·계좌·수량이 없다.
        String parameters = jdbc.sql("""
                        SELECT CAST(t.fixed_parameters AS CHAR) FROM job_task t WHERE t.job_request_id = ?
                        """)
                .param(com.kharmine.common.domain.id.UuidV7.toBytes(UUID.fromString(refreshId)))
                .query(String.class)
                .single();
        assertThat(parameters).doesNotContain(userId).doesNotContain(accounts[0]).doesNotContain("quantity")
                .doesNotContain(email);
        // USD 10주 × 100 × 1,400 = 1,400,000 KRW.
        assertDecimal(assetsByKey(alice, "").get(US.toString()).path("valueKrw"), "1400000");
        assertDecimal(assetsByKey(alice, "").get(US.toString()).path("fxRate"), "1400");
    }

    @Test
    void missingFxRateLeavesForeignPositionsWithoutAValue() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "달러");
        Map<String, Object> noCash = new LinkedHashMap<>(buy(account, US, "10", "100"));
        noCash.put("affectsCash", false);
        recordOk(alice, noCash);
        worker.adapter.use(Scenario.FX_MISSING);
        String refreshId = refresh(alice, "PAGE_OPEN");
        worker.drain();

        assertThat(alice.get("/market-data/refreshes/" + refreshId).data().path("status").asString())
                .isEqualTo("PARTIAL");
        JsonNode row = assetsByKey(alice, "").get(US.toString());
        assertThat(row.path("valueKrw").isNull()).isTrue();
        assertDecimal(row.path("price"), "100");
        assertThat(row.path("fxRate").isNull()).isTrue();
        assertThat(alice.get("/assets").data().path("unfilteredSummary").path("totalValueKrw").isNull()).isTrue();
    }

    @Test
    @DisplayName("휴장일 환율은 최신으로 보이고, 외화 자산이 있는 사용자에게만 고시일을 알려 준다")
    void aHolidayRateIsFreshAndItsDateIsShown() {
        ApiClient holder = loggedIn(verifiedUser());
        Map<String, Object> noCash = new LinkedHashMap<>(buy(createAccount(holder, "달러"), US, "10", "100"));
        noCash.put("affectsCash", false);
        recordOk(holder, noCash);
        refresh(holder, "PAGE_OPEN");
        worker.drain();
        // 모의 환율은 고시가 아니므로 문구가 없다.
        assertThat(holder.get("/market-data/status").data().path("pastFxRateDate").isNull()).isTrue();

        // 연휴 사흘째: 방금 확인했지만 고시는 사흘 전 것이다.
        java.time.LocalDate published = java.time.LocalDate.ofInstant(
                clock.instant(), java.time.ZoneId.of("Asia/Seoul")).minusDays(3);
        jdbc.sql("""
                        UPDATE fx_snapshot s JOIN fx_current c ON c.fx_snapshot_id = s.id
                        SET s.as_of = ?, s.price_source = 'LIVE' WHERE c.quote_currency = 'USD'
                        """)
                .param(published.atTime(14, 59, 59))
                .update();

        assertThat(holder.get("/market-data/status").data().path("pastFxRateDate").asString())
                .isEqualTo(published.toString());
        assertThat(assetsByKey(holder, "").get(US.toString()).path("freshness").asString()).isEqualTo("FRESH");
        ApiClient wonOnly = loggedIn(verifiedUser());
        assertThat(wonOnly.get("/market-data/status").data().path("pastFxRateDate").isNull()).isTrue();

        // 확인하지 못한 채 36시간이 지나면 최신이 아니다.
        jdbc.sql("UPDATE fx_current SET last_success_at = last_success_at - INTERVAL 37 HOUR WHERE quote_currency = 'USD'")
                .update();
        assertThat(assetsByKey(holder, "").get(US.toString()).path("freshness").asString()).isEqualTo("STALE");
    }

    @Test
    void staleAsOfFromTheProviderIsShownAsStale() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);
        worker.adapter.use(Scenario.STALE_AS_OF);
        refresh(alice, "PAGE_OPEN");
        worker.drain();

        JsonNode summary = alice.get("/assets").data().path("unfilteredSummary");
        // 기준시각이 48시간 전이면 계산은 하되 최신이 아니라고 표시한다.
        assertDecimal(summary.path("totalValueKrw"), "10000000");
        assertThat(summary.path("freshness").asString()).isEqualTo("STALE");
    }

    @Test
    @DisplayName("AT-42 워커가 처리 중에 죽으면 임대가 끝난 뒤 다른 워커가 이어받는다")
    void at42_taskIsTakenOverAfterTheLeaseExpires() {
        ApiClient alice = loggedIn(verifiedUser());
        LedgerFixture.userALedger(alice);
        String refreshId = refresh(alice, "PAGE_OPEN");

        // 첫 워커가 가져간 뒤 아무것도 하지 못하고 죽었다.
        var claimed = queue.claimNext("dead-worker", clock.instant(), LightweightTaskRunner.LEASE,
                Set.of(JobQueue.ExecutionMode.LIGHTWEIGHT), 3).orElseThrow();
        assertThat(alice.get("/market-data/refreshes/" + refreshId).data().path("status").asString())
                .isEqualTo("RUNNING");
        // 임대가 살아 있는 동안에는 다른 워커가 가져가지 못한다.
        assertThat(worker.drain()).isZero();

        clock.advance(LightweightTaskRunner.LEASE.plusSeconds(1));
        assertThat(worker.drain()).isEqualTo(1);

        assertThat(alice.get("/market-data/refreshes/" + refreshId).data().path("status").asString())
                .isEqualTo("DONE");
        assertDecimal(alice.get("/assets").data().path("unfilteredSummary").path("totalValueKrw"), "10000000");
        // 죽었던 워커가 뒤늦게 결과를 쓰려 해도 반영되지 않는다(임대 상실).
        assertThat(queue.complete(claimed.taskId(), "dead-worker", claimed.attemptNo(), JobQueue.JobStatus.FAILED,
                        LightweightTaskRunner.counts(0, 0, 3, 0), "LATE", clock.instant()))
                .isFalse();
        assertThat(queue.heartbeat(claimed.taskId(), "dead-worker", clock.instant(), LightweightTaskRunner.LEASE))
                .isFalse();
        assertThat(alice.get("/market-data/refreshes/" + refreshId).data().path("status").asString())
                .isEqualTo("DONE");
        // 시도 기록: 1번은 임대 만료, 2번은 정상 종료.
        assertThat(jdbc.sql("""
                                SELECT GROUP_CONCAT(CONCAT(attempt_no, ':', COALESCE(error_code, 'OK')) ORDER BY attempt_no)
                                FROM job_task_attempt WHERE task_id = ?
                                """)
                        .param(com.kharmine.common.domain.id.UuidV7.toBytes(claimed.taskId()))
                        .query(String.class)
                        .single())
                .isEqualTo("1:LEASE_EXPIRED,2:OK");
    }
}
