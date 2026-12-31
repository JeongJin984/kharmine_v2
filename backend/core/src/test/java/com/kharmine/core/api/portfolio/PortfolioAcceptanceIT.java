package com.kharmine.core.api.portfolio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.PortfolioEvaluator.Evaluation;
import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.FakeReportBodyStore;
import com.kharmine.core.support.LedgerFixture;
import com.kharmine.core.support.TestWorker;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * M3 포트폴리오·평가 인수 테스트 (TEST 4장): AT-15~24, 26~29, 40, 45, 58, 68~70, 79, 80,
 * 그리고 계획 발행의 저장소 장애(AT-77 일부)와 계좌 보관 시 배정 종료(AT-35 나머지).
 * 기준 fixture: 목표 X40/Y30/Z20/현금10, 허용 3%p → 총액 10,000,000, 현재 45/25/20/10, 이탈 +5/−5/0/0.
 */
class PortfolioAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JobQueue queue;

    @Autowired
    MarketDataStore marketData;

    @Autowired
    Ids ids;

    @Autowired
    PortfolioEvaluator evaluator;

    @Autowired
    RecalculationRequests recalculations;

    @Autowired
    com.kharmine.common.application.community.BadgeService badges;

    @Autowired
    PortfolioStore portfolioStore;

    @Autowired
    AssetAccountService accountService;

    @Autowired
    FakeReportBodyStore storage;

    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    TestWorker worker;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        // 가격과 작업 큐는 전 사용자가 함께 쓴다. 다른 테스트가 남긴 것이 섞이지 않게 한다.
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        jdbc.sql("DELETE FROM price_fetch_inflight").update();
        jdbc.sql("DELETE FROM price_current").update();
        jdbc.sql("DELETE FROM fx_current").update();
        jdbc.sql("DELETE FROM instrument_mapping_issue WHERE status = 'UNSUPPORTED'").update();
        storage.resetFaults();
        worker = new TestWorker(queue, marketData, ids, clock, evaluator, recalculations, badges);
    }

    // --- 도우미 ---

    /** 사용자 A의 fixture: 계좌 2개, 포트폴리오 1개, 슬롯 4개 배정, 시세 갱신까지. */
    private record Fixture(
            ApiClient client, String email, String account1, String account2, String portfolioId,
            Map<String, String> slotByKey) {
    }

    private static final String KEY_CASH = "CASH:KRW";

    private static String key(UUID instrument) {
        return "SECURITY:" + instrument;
    }

    private Fixture fixture() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String[] accounts = LedgerFixture.userALedger(client);
        String portfolioId = createPortfolio(client, "장기 성장");
        Map<String, String> slots = slots(client);
        // 계좌1의 KRW 현금(0원)은 배정하지 않는다. fixture는 4개 슬롯이다.
        List<String> toAllocate = List.of(
                slots.get(key(LedgerFixture.X)), slots.get(key(LedgerFixture.Y)), slots.get(key(LedgerFixture.Z)),
                slots.get(accounts[1] + ":" + KEY_CASH));
        allocateOk(client, portfolioId, toAllocate);
        refreshPrices(client, portfolioId);
        return new Fixture(client, email, accounts[0], accounts[1], portfolioId, slots);
    }

    private static String createPortfolio(ApiClient client, String name) {
        ApiClient.Response response = client.send(
                "POST", "/portfolios", Map.of("name", name), Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("portfolioId").asString();
    }

    /** 종목 슬롯은 항목 키로, 현금 슬롯은 "계좌ID:CASH:통화"로 찾는다. */
    private static Map<String, String> slots(ApiClient client) {
        Map<String, String> result = new LinkedHashMap<>();
        for (JsonNode slot : client.get("/asset-slots").data().path("items")) {
            String slotId = slot.path("assetSlotId").asString();
            if (slot.path("kind").asString().equals("CASH")) {
                result.put(slot.path("accountId").asString() + ":CASH:" + slot.path("currency").asString(), slotId);
            } else {
                result.put("SECURITY:" + slot.path("instrumentId").asString(), slotId);
            }
        }
        return result;
    }

    private static ApiClient.Response allocate(ApiClient client, String portfolioId, List<String> slotIds) {
        return client.send(
                "POST", "/portfolios/" + portfolioId + "/allocations", Map.of("assetSlotIds", slotIds),
                Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static void allocateOk(ApiClient client, String portfolioId, List<String> slotIds) {
        ApiClient.Response response = allocate(client, portfolioId, slotIds);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        assertThat(response.data().path("items")).hasSize(slotIds.size());
    }

    private void refreshPrices(ApiClient client, String portfolioId) {
        ApiClient.Response response = client.post(
                "/market-data/refreshes",
                Map.of("scope", "PORTFOLIO", "targetId", portfolioId, "trigger", "PAGE_OPEN"));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(202);
        worker.drain();
    }

    private static Map<String, Object> target(String key, String weight) {
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("key", key);
        target.put("targetWeightPct", weight);
        return target;
    }

    private static List<Map<String, Object>> fixtureTargets() {
        return List.of(
                target(key(LedgerFixture.X), "40"), target(key(LedgerFixture.Y), "30"),
                target(key(LedgerFixture.Z), "20"), target(KEY_CASH, "10"));
    }

    private static String draftEtag(ApiClient client, String portfolioId) {
        return client.get("/portfolios/" + portfolioId + "/plan-draft").etag();
    }

    private static ApiClient.Response saveDraft(
            ApiClient client, String portfolioId, List<Map<String, Object>> targets, String title, String markdown,
            String reason) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("targets", targets);
        body.put("reportTitle", title);
        body.put("reportSummary", "요약");
        body.put("thesisMarkdown", markdown);
        body.put("changeReason", reason);
        return client.send(
                "PUT", "/portfolios/" + portfolioId + "/plan-draft", body,
                Map.of("If-Match", draftEtag(client, portfolioId)));
    }

    private static ApiClient.Response publish(ApiClient client, String portfolioId, String etag, String idempotencyKey) {
        return client.send(
                "POST", "/portfolios/" + portfolioId + "/plans", null,
                Map.of("If-Match", etag, "Idempotency-Key", idempotencyKey));
    }

    /** 초안 저장 + 발행 + 재계산 처리. 발행한 버전 번호를 돌려준다. */
    private int publishPlan(
            ApiClient client, String portfolioId, List<Map<String, Object>> targets, String title, String markdown,
            String reason) {
        ApiClient.Response saved = saveDraft(client, portfolioId, targets, title, markdown, reason);
        assertThat(saved.status()).as(saved.body().toString()).isEqualTo(200);
        ApiClient.Response published =
                publish(client, portfolioId, saved.etag(), LedgerFixture.key());
        assertThat(published.status()).as(published.body().toString()).isEqualTo(201);
        worker.drain();
        return published.data().path("versionNumber").asInt();
    }

    private static JsonNode detail(ApiClient client, String portfolioId) {
        ApiClient.Response response = client.get("/portfolios/" + portfolioId);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response.data();
    }

    private static Map<String, JsonNode> items(JsonNode detail) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        detail.path("items").forEach(item -> result.put(item.path("key").asString(), item));
        return result;
    }

    private static void assertDecimal(JsonNode node, String expected) {
        assertThat(node.isNull()).as("value is null").isFalse();
        assertThat(new BigDecimal(node.asString())).isEqualByComparingTo(expected);
    }

    private UUID userId(String email) {
        return UuidV7.fromBytes(
                jdbc.sql("SELECT id FROM app_user WHERE email = ?").param(email).query(byte[].class).single());
    }

    private static <T> List<T> together(List<Callable<T>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> call : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // --- 평가 ---

    @Test
    void at19_fixtureGivesExpectedWeightsAndDrift() {
        Fixture f = fixture();
        // 계획이 없으면 목표·이탈이 없다.
        JsonNode before = detail(f.client(), f.portfolioId());
        assertThat(before.path("portfolio").path("status").asString()).isEqualTo("DRAFT");
        assertThat(before.path("portfolio").path("currentPlan").isNull()).isTrue();
        assertThat(items(before).get(key(LedgerFixture.X)).path("targetWeightPct").isNull()).isTrue();
        assertThat(items(before).get(key(LedgerFixture.X)).path("driftState").asString()).isEqualTo("NOT_CALCULABLE");

        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "장기 성장 계획", "## 투자 목적\n본문", null);

        JsonNode detail = detail(f.client(), f.portfolioId());
        JsonNode valuation = detail.path("portfolio").path("valuation");
        assertThat(detail.path("portfolio").path("status").asString()).isEqualTo("ACTIVE");
        assertDecimal(valuation.path("totalValueKrw"), "10000000");
        assertThat(valuation.path("calculationStatus").asString()).isEqualTo("COMPLETE");
        assertThat(valuation.path("freshness").asString()).isEqualTo("FRESH");
        assertThat(valuation.path("priceSource").asString()).isEqualTo("MOCK");
        assertThat(valuation.path("outOfBandCount").asInt()).isEqualTo(2);
        // worker가 같은 입력으로 스냅샷을 만들었다.
        assertThat(valuation.path("recalculationPending").asBoolean()).isFalse();
        assertThat(valuation.path("snapshotId").isNull()).isFalse();

        Map<String, JsonNode> items = items(detail);
        assertThat(items).hasSize(4);
        JsonNode x = items.get(key(LedgerFixture.X));
        assertDecimal(x.path("valueKrw"), "4500000");
        assertDecimal(x.path("targetWeightPct"), "40");
        assertDecimal(x.path("currentWeightPct"), "45");
        assertDecimal(x.path("driftPp"), "5");
        assertDecimal(x.path("tolerancePp"), "3");
        assertThat(x.path("driftState").asString()).isEqualTo("OUT_OF_BAND");
        JsonNode y = items.get(key(LedgerFixture.Y));
        assertDecimal(y.path("currentWeightPct"), "25");
        assertDecimal(y.path("driftPp"), "-5");
        assertThat(y.path("driftState").asString()).isEqualTo("OUT_OF_BAND");
        JsonNode z = items.get(key(LedgerFixture.Z));
        assertDecimal(z.path("currentWeightPct"), "20");
        assertDecimal(z.path("driftPp"), "0");
        assertThat(z.path("driftState").asString()).isEqualTo("IN_BAND");
        JsonNode cash = items.get(KEY_CASH);
        assertDecimal(cash.path("currentWeightPct"), "10");
        assertThat(cash.path("driftState").asString()).isEqualTo("IN_BAND");

        // 저장된 스냅샷도 같은 값이다.
        String snapshotId = valuation.path("snapshotId").asString();
        JsonNode snapshot = f.client().get("/portfolios/" + f.portfolioId() + "/snapshots/" + snapshotId).data();
        assertDecimal(snapshot.path("snapshot").path("totalValueKrw"), "10000000");
        assertThat(snapshot.path("snapshot").path("planVersionNumber").asInt()).isEqualTo(1);
        assertThat(snapshot.path("items")).hasSize(4);
        assertThat(snapshot.path("inputs").path("ALLOCATION").asInt()).isEqualTo(4);
        assertThat(snapshot.path("inputs").path("PRICE_SNAPSHOT").asInt()).isEqualTo(3);

        // 목록에도 같은 요약이 나온다.
        JsonNode listed = f.client().get("/portfolios").data().path("items").get(0);
        assertDecimal(listed.path("valuation").path("totalValueKrw"), "10000000");
        assertThat(listed.path("currentPlan").path("versionNumber").asInt()).isEqualTo(1);
    }

    @Test
    void at21_accountFilterNarrowsTheListButNotTheDenominator() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);

        JsonNode filtered = f.client().get("/portfolios/" + f.portfolioId() + "?accountId=" + f.account1()).data();

        assertThat(filtered.path("partialView").asBoolean()).isTrue();
        assertThat(filtered.path("holdings")).hasSize(2);
        Map<String, JsonNode> items = items(filtered);
        assertThat(items.keySet()).containsExactlyInAnyOrder(key(LedgerFixture.X), key(LedgerFixture.Z));
        // 비중과 총액은 포트폴리오 전체 기준 그대로다.
        assertDecimal(items.get(key(LedgerFixture.X)).path("currentWeightPct"), "45");
        assertDecimal(items.get(key(LedgerFixture.Z)).path("currentWeightPct"), "20");
        assertDecimal(filtered.path("portfolio").path("valuation").path("totalValueKrw"), "10000000");
        assertThat(detail(f.client(), f.portfolioId()).path("partialView").asBoolean()).isFalse();
    }

    @Test
    void at22_targetOnlyAndHoldingOnlyItemsAreShown() {
        Fixture f = fixture();
        // Z는 보유만(목표 없음), USD 종목은 목표만(보유 없음).
        publishPlan(
                f.client(), f.portfolioId(),
                List.of(target(key(LedgerFixture.X), "50"), target(key(LedgerFixture.Y), "30"),
                        target(key(LedgerFixture.US), "10"), target(KEY_CASH, "10")),
                "계획", "본문", null);

        Map<String, JsonNode> items = items(detail(f.client(), f.portfolioId()));

        assertThat(items).hasSize(5);
        JsonNode holdingOnly = items.get(key(LedgerFixture.Z));
        assertDecimal(holdingOnly.path("targetWeightPct"), "0");
        assertDecimal(holdingOnly.path("currentWeightPct"), "20");
        assertDecimal(holdingOnly.path("driftPp"), "20");
        assertThat(holdingOnly.path("driftState").asString()).isEqualTo("OUT_OF_BAND");
        JsonNode targetOnly = items.get(key(LedgerFixture.US));
        assertDecimal(targetOnly.path("valueKrw"), "0");
        assertDecimal(targetOnly.path("currentWeightPct"), "0");
        assertDecimal(targetOnly.path("driftPp"), "-10");
        assertThat(targetOnly.path("symbol").asString()).isEqualTo("KHUS");
    }

    @Test
    void at26_oneMissingPriceRemovesTotalAndAllWeights() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        jdbc.sql("DELETE FROM price_current WHERE instrument_id = ?").param(UuidV7.toBytes(LedgerFixture.Y)).update();

        JsonNode detail = detail(f.client(), f.portfolioId());
        JsonNode valuation = detail.path("portfolio").path("valuation");

        assertThat(valuation.path("totalValueKrw").isNull()).isTrue();
        assertDecimal(valuation.path("knownValueKrw"), "7500000");
        assertThat(valuation.path("calculationStatus").asString()).isEqualTo("INCOMPLETE");
        assertThat(valuation.path("freshness").asString()).isEqualTo("MISSING");
        assertThat(valuation.path("unknownAssetSlotIds").get(0).asString())
                .isEqualTo(f.slotByKey().get(key(LedgerFixture.Y)));
        // 나머지를 100%로 다시 맞추지 않는다. 모든 비중·이탈이 없다.
        for (JsonNode item : detail.path("items")) {
            assertThat(item.path("currentWeightPct").isNull()).isTrue();
            assertThat(item.path("driftPp").isNull()).isTrue();
            assertThat(item.path("driftState").asString()).isEqualTo("NOT_CALCULABLE");
        }
        assertThat(items(detail).get(key(LedgerFixture.Y)).path("valueKrw").isNull()).isTrue();
        assertDecimal(items(detail).get(key(LedgerFixture.X)).path("valueKrw"), "4500000");
    }

    @Test
    void at27_failedRefreshKeepsLastPriceAndMarksUnverified() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        marketData.markPriceFailure(LedgerFixture.X, clock.instant().plusSeconds(1));
        clock.advance(Duration.ofSeconds(2));

        JsonNode detail = detail(f.client(), f.portfolioId());

        // 0원이 되지 않고 마지막 가격으로 계산한다.
        assertDecimal(detail.path("portfolio").path("valuation").path("totalValueKrw"), "10000000");
        assertThat(detail.path("portfolio").path("valuation").path("freshness").asString()).isEqualTo("STALE");
        JsonNode x = items(detail).get(key(LedgerFixture.X));
        assertDecimal(x.path("driftPp"), "5");
        assertThat(x.path("driftState").asString()).isEqualTo("UNVERIFIED");
        assertThat(items(detail).get(key(LedgerFixture.Y)).path("driftState").asString()).isEqualTo("OUT_OF_BAND");
    }

    @Test
    void at28_emptyPortfolioIsZeroValueWithoutWeights() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String portfolioId = createPortfolio(client, "빈 포트폴리오");

        JsonNode valuation = detail(client, portfolioId).path("portfolio").path("valuation");

        assertThat(valuation.path("calculationStatus").asString()).isEqualTo("ZERO_VALUE");
        assertDecimal(valuation.path("totalValueKrw"), "0");
        assertThat(detail(client, portfolioId).path("items")).isEmpty();
    }

    @Test
    void at29_usdHoldingIsConvertedToKrw() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String account = LedgerFixture.createAccount(client, "해외");
        Map<String, Object> buy = new LinkedHashMap<>(LedgerFixture.buy(account, LedgerFixture.US, "10", "100"));
        buy.put("affectsCash", false);
        LedgerFixture.recordOk(client, buy);
        String portfolioId = createPortfolio(client, "해외 주식");
        allocateOk(client, portfolioId, List.of(slots(client).get(key(LedgerFixture.US))));
        refreshPrices(client, portfolioId);

        JsonNode detail = detail(client, portfolioId);

        // 10주 × 100 USD × 1,400 = 1,400,000 KRW
        assertDecimal(detail.path("portfolio").path("valuation").path("totalValueKrw"), "1400000");
        JsonNode holding = detail.path("holdings").get(0);
        assertDecimal(holding.path("price"), "100");
        assertDecimal(holding.path("fxRate"), "1400");

        // 환율이 없으면 총액도 없다.
        jdbc.sql("DELETE FROM fx_current").update();
        JsonNode missing = detail(client, portfolioId).path("portfolio").path("valuation");
        assertThat(missing.path("totalValueKrw").isNull()).isTrue();
        assertThat(missing.path("calculationStatus").asString()).isEqualTo("INCOMPLETE");
    }

    @Test
    void at79_unsupportedInstrumentIsExcludedAndTheRestIsCalculated() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        jdbc.sql("""
                        INSERT INTO instrument_mapping_issue (id, created_at, updated_at, version, provider_id,
                            issue_type, instrument_id, status)
                        SELECT ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, p.id, 'UNMAPPED_INSTRUMENT', ?, 'UNSUPPORTED'
                        FROM market_data_provider p WHERE p.active = TRUE
                        """)
                .params(UuidV7.toBytes(UUID.randomUUID()), UuidV7.toBytes(LedgerFixture.Z))
                .update();
        try {
            JsonNode detail = detail(f.client(), f.portfolioId());
            JsonNode valuation = detail.path("portfolio").path("valuation");

            // 가격 누락(INCOMPLETE)과 다르다: 그 슬롯만 빼고 나머지로 계산한다.
            assertThat(valuation.path("calculationStatus").asString()).isEqualTo("COMPLETE");
            assertDecimal(valuation.path("totalValueKrw"), "8000000");
            assertThat(valuation.path("excludedAssetSlotIds")).hasSize(1);
            assertThat(valuation.path("excludedAssetSlotIds").get(0).asString())
                    .isEqualTo(f.slotByKey().get(key(LedgerFixture.Z)));
            assertThat(valuation.path("unknownAssetSlotIds")).isEmpty();
            JsonNode z = items(detail).get(key(LedgerFixture.Z));
            assertThat(z.path("driftState").asString()).isEqualTo("NOT_CALCULABLE");
            assertThat(z.path("valueKrw").isNull()).isTrue();
            assertThat(z.path("currentWeightPct").isNull()).isTrue();
            // 4,500,000 / 8,000,000
            assertDecimal(items(detail).get(key(LedgerFixture.X)).path("currentWeightPct"), "56.25");
        } finally {
            jdbc.sql("DELETE FROM instrument_mapping_issue WHERE status = 'UNSUPPORTED'").update();
        }
    }

    // --- 배정 ---

    @Test
    void at15_concurrentDoubleAllocationLeavesExactlyOne() throws Exception {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String account = LedgerFixture.createAccount(client, "계좌");
        LedgerFixture.recordOk(client, LedgerFixture.cashIn(account, "1000000"));
        String slot = slots(client).get(account + ":" + KEY_CASH);

        for (int round = 0; round < 5; round++) {
            String first = createPortfolio(client, "A" + round);
            String second = createPortfolio(client, "B" + round);
            ApiClient other = loggedIn(email);
            List<ApiClient.Response> responses = together(List.of(
                    () -> allocate(client, first, List.of(slot)),
                    () -> allocate(other, second, List.of(slot))));

            assertThat(responses.stream().map(ApiClient.Response::status))
                    .as(responses.toString())
                    .containsExactlyInAnyOrder(201, 409);
            ApiClient.Response rejected =
                    responses.stream().filter(response -> response.status() == 409).findFirst().orElseThrow();
            assertThat(rejected.errorCode()).isEqualTo("ALLOCATION_CONFLICT");
            // 슬롯별 활성 배정은 0 또는 1.
            assertThat(jdbc.sql("SELECT COUNT(*) FROM portfolio_allocation WHERE asset_slot_id = ? AND valid_to IS NULL")
                            .param(UuidV7.toBytes(UUID.fromString(slot)))
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
            // 다음 회차를 위해 해제한다.
            JsonNode active = activeAllocation(client, List.of(first, second), slot);
            ApiClient.Response ended = client.send(
                    "DELETE", "/allocations/" + active.path("allocationId").asString(), null,
                    Map.of("If-Match", "\"v" + active.path("version").asInt() + "\""));
            assertThat(ended.status()).isEqualTo(204);
        }
    }

    private static JsonNode activeAllocation(ApiClient client, List<String> portfolioIds, String slot) {
        for (String portfolioId : portfolioIds) {
            for (JsonNode allocation :
                    client.get("/portfolios/" + portfolioId + "/allocations?active=true").data().path("items")) {
                if (allocation.path("assetSlotId").asString().equals(slot)) {
                    return allocation;
                }
            }
        }
        throw new AssertionError("no active allocation");
    }

    @Test
    void at16_moveIsExplicitKeepsHistoryAndNeverTouchesTheLedger() {
        Fixture f = fixture();
        String other = createPortfolio(f.client(), "다른 목적");
        String slotX = f.slotByKey().get(key(LedgerFixture.X));
        JsonNode holdingsBefore = f.client().get("/asset-slots").data();
        long entriesBefore = jdbc.sql("SELECT COUNT(*) FROM ledger_entry_revision").query(Long.class).single();

        // 일반 배정은 기존 배정을 조용히 빼앗지 않는다.
        ApiClient.Response conflict = allocate(f.client(), other, List.of(slotX));
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.errorCode()).isEqualTo("ALLOCATION_CONFLICT");
        assertThat(conflict.body().path("error").path("details").path("portfolioId").asString())
                .isEqualTo(f.portfolioId());

        JsonNode current = activeAllocation(f.client(), List.of(f.portfolioId()), slotX);
        String allocationId = current.path("allocationId").asString();
        // 버전 없이는 옮길 수 없다.
        assertThat(f.client().send("PATCH", "/allocations/" + allocationId, Map.of("portfolioId", other),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(428);
        ApiClient.Response moved = f.client().send(
                "PATCH", "/allocations/" + allocationId, Map.of("portfolioId", other),
                Map.of("If-Match", "\"v" + current.path("version").asInt() + "\"", "Idempotency-Key",
                        LedgerFixture.key()));
        assertThat(moved.status()).as(moved.body().toString()).isEqualTo(200);
        assertThat(moved.data().path("portfolioId").asString()).isEqualTo(other);
        assertThat(moved.data().path("allocationId").asString()).isNotEqualTo(allocationId);

        // 이전 배정은 이력으로 남는다.
        JsonNode history = f.client().get("/portfolios/" + f.portfolioId() + "/allocations").data().path("items");
        assertThat(history).hasSize(4);
        JsonNode old = null;
        for (JsonNode allocation : history) {
            if (allocation.path("allocationId").asString().equals(allocationId)) {
                old = allocation;
            }
        }
        assertThat(old).isNotNull();
        assertThat(old.path("validTo").isNull()).isFalse();
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/allocations?active=true").data().path("items"))
                .hasSize(3);
        // 분모는 배정된 자산뿐이다: X(4,500,000)가 빠졌다.
        assertDecimal(detail(f.client(), f.portfolioId()).path("portfolio").path("valuation").path("totalValueKrw"),
                "5500000");
        assertDecimal(detail(f.client(), other).path("portfolio").path("valuation").path("totalValueKrw"), "4500000");

        // 해제해도 원장·보유는 그대로다.
        JsonNode movedAllocation = activeAllocation(f.client(), List.of(other), slotX);
        assertThat(f.client().send("DELETE", "/allocations/" + movedAllocation.path("allocationId").asString(), null,
                                Map.of("If-Match", "\"v" + movedAllocation.path("version").asInt() + "\""))
                        .status())
                .isEqualTo(204);
        assertThat(f.client().get("/asset-slots").data()).isEqualTo(holdingsBefore);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM ledger_entry_revision").query(Long.class).single())
                .isEqualTo(entriesBefore);

        // 미배정 자산 조회 (PF-09).
        JsonNode unallocated = f.client().get("/assets?allocationStatus=UNALLOCATED").data().path("items");
        assertThat(unallocated).anySatisfy(item ->
                assertThat(item.path("assetSlotId").asString()).isEqualTo(slotX));
        JsonNode allocated = f.client().get("/assets?allocationStatus=ALLOCATED").data().path("items");
        assertThat(allocated).hasSize(3);
        assertThat(allocated).allSatisfy(item ->
                assertThat(item.path("allocations").get(0).path("portfolioId").asString()).isEqualTo(f.portfolioId()));
    }

    private static ApiClient.Response allocatePart(ApiClient client, String portfolioId, String slotId, String quantity) {
        return client.send(
                "POST", "/portfolios/" + portfolioId + "/allocations",
                Map.of("shares", List.of(Map.of("assetSlotId", slotId, "quantity", quantity))),
                Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static ApiClient.Response changeAllocation(ApiClient client, JsonNode allocation, Map<String, Object> body) {
        return client.send(
                "PATCH", "/allocations/" + allocation.path("allocationId").asString(), body,
                Map.of("If-Match", "\"v" + allocation.path("version").asInt() + "\"", "Idempotency-Key",
                        LedgerFixture.key()));
    }

    private static Map<String, Object> withReductions(Map<String, Object> transaction, Map<String, String> reductions) {
        Map<String, Object> body = new LinkedHashMap<>(transaction);
        body.put("allocationReductions", reductions.entrySet().stream()
                .map(entry -> Map.of("allocationId", entry.getKey(), "quantity", entry.getValue()))
                .toList());
        return body;
    }

    private static ApiClient.Response record(ApiClient client, Map<String, Object> body) {
        return client.send("POST", "/transactions", body, Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static JsonNode asset(ApiClient client, String slotId) {
        for (JsonNode item : client.get("/assets").data().path("items")) {
            if (item.path("assetSlotId").asString().equals(slotId)) {
                return item;
            }
        }
        throw new AssertionError("no asset");
    }

    private static JsonNode holdingOf(ApiClient client, String portfolioId, String slotId) {
        for (JsonNode holding : detail(client, portfolioId).path("holdings")) {
            if (holding.path("assetSlotId").asString().equals(slotId)) {
                return holding;
            }
        }
        throw new AssertionError("no holding");
    }

    /** X 100주를 A 60주, B 30주로 나눈 상태. */
    private record Split(ApiClient client, String email, String account, String a, String b, String slotX, String cash) {
    }

    private Split split() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String account = LedgerFixture.createAccount(client, "나눌 계좌");
        LedgerFixture.recordOk(client, LedgerFixture.cashIn(account, "10000000"));
        LedgerFixture.recordOk(client, LedgerFixture.buy(account, LedgerFixture.X, "100", "50000"));
        String a = createPortfolio(client, "A");
        String b = createPortfolio(client, "B");
        String slotX = slots(client).get(key(LedgerFixture.X));
        assertThat(allocatePart(client, a, slotX, "60").status()).isEqualTo(201);
        ApiClient.Response second = allocatePart(client, b, slotX, "30");
        assertThat(second.status()).as(second.body().toString()).isEqualTo(201);
        assertDecimal(second.data().path("items").get(0).path("quantity"), "30");
        refreshPrices(client, a);
        return new Split(client, email, account, a, b, slotX, slots(client).get(account + ":" + KEY_CASH));
    }

    @Test
    void at87_anAssetIsSplitByQuantityAndEachPortfolioIsValuedOnItsShare() {
        Split s = split();
        assertDecimal(holdingOf(s.client(), s.a(), s.slotX()).path("quantity"), "60");
        assertDecimal(holdingOf(s.client(), s.a(), s.slotX()).path("valueKrw"), "3000000");
        assertDecimal(holdingOf(s.client(), s.b(), s.slotX()).path("valueKrw"), "1500000");
        JsonNode asset = asset(s.client(), s.slotX());
        assertThat(asset.path("allocationStatus").asString()).isEqualTo("PARTIAL");
        assertDecimal(asset.path("unallocatedQuantity"), "10");
        assertThat(asset.path("allocations")).hasSize(2);

        // 남은 10주보다 많이, 같은 포트폴리오에 두 번, 전량과 섞어서는 배정할 수 없다.
        String c = createPortfolio(s.client(), "C");
        ApiClient.Response tooMany = allocatePart(s.client(), c, s.slotX(), "11");
        assertThat(tooMany.status()).isEqualTo(422);
        assertThat(tooMany.errorCode()).isEqualTo("ALLOCATION_EXCEEDED");
        assertDecimal(tooMany.body().path("error").path("details").path("available"), "10");
        assertThat(allocatePart(s.client(), s.a(), s.slotX(), "1").errorCode()).isEqualTo("ALLOCATION_CONFLICT");
        assertThat(allocate(s.client(), c, List.of(s.slotX())).errorCode()).isEqualTo("ALLOCATION_CONFLICT");
        for (String wrong : List.of("0", "-1", "0.00000000001")) {
            assertThat(allocatePart(s.client(), c, s.slotX(), wrong).status()).as(wrong).isEqualTo(400);
        }

        // 더 산 수량은 미배정으로 남는다.
        LedgerFixture.recordOk(s.client(), LedgerFixture.buy(s.account(), LedgerFixture.X, "5", "50000"));
        assertDecimal(asset(s.client(), s.slotX()).path("unallocatedQuantity"), "15");
        assertDecimal(holdingOf(s.client(), s.a(), s.slotX()).path("quantity"), "60");

        // 수량 변경, 합치는 이동, 전량으로 변경. 이전 배정은 이력으로 남는다.
        JsonNode inA = activeAllocation(s.client(), List.of(s.a()), s.slotX());
        assertThat(changeAllocation(s.client(), inA, Map.of("quantity", "76")).errorCode())
                .isEqualTo("ALLOCATION_EXCEEDED");
        assertThat(changeAllocation(s.client(), inA, Map.of("whole", true)).errorCode()).isEqualTo("ALLOCATION_CONFLICT");
        assertThat(changeAllocation(s.client(), inA, Map.of("whole", true, "quantity", "1")).status()).isEqualTo(400);
        ApiClient.Response resized = changeAllocation(s.client(), inA, Map.of("quantity", "75"));
        assertThat(resized.status()).as(resized.body().toString()).isEqualTo(200);
        assertThat(asset(s.client(), s.slotX()).path("allocationStatus").asString()).isEqualTo("ALLOCATED");
        assertThat(changeAllocation(s.client(), inA, Map.of("quantity", "50")).errorCode()).isEqualTo("VERSION_CONFLICT");
        ApiClient.Response merged = changeAllocation(s.client(), resized.data(), Map.of("portfolioId", s.b()));
        assertThat(merged.status()).as(merged.body().toString()).isEqualTo(200);
        assertDecimal(merged.data().path("quantity"), "105");
        ApiClient.Response whole = changeAllocation(s.client(), merged.data(), Map.of("whole", true));
        assertThat(whole.status()).as(whole.body().toString()).isEqualTo(200);
        assertThat(whole.data().path("quantity").isNull()).isTrue();
        assertThat(s.client().get("/portfolios/" + s.a() + "/allocations").data().path("items")).hasSize(2);
    }

    @Test
    void at87_concurrentSharesNeverExceedTheHolding() throws Exception {
        Split s = split();
        String c = createPortfolio(s.client(), "C");
        String d = createPortfolio(s.client(), "D");
        ApiClient other = loggedIn(s.email());
        List<ApiClient.Response> responses = together(List.of(
                () -> allocatePart(s.client(), c, s.slotX(), "10"), () -> allocatePart(other, d, s.slotX(), "10")));
        assertThat(responses.stream().map(ApiClient.Response::status))
                .as(responses.toString())
                .containsExactlyInAnyOrder(201, 422);
        assertDecimal(asset(s.client(), s.slotX()).path("unallocatedQuantity"), "0");
    }

    @Test
    void at88_aSaleTakesFromTheChosenPortfolioAndIsRefusedWithoutAChoice() {
        Split s = split();
        String inA = activeAllocation(s.client(), List.of(s.a()), s.slotX()).path("allocationId").asString();
        String inB = activeAllocation(s.client(), List.of(s.b()), s.slotX()).path("allocationId").asString();
        Map<String, Object> sale = LedgerFixture.sell(s.account(), LedgerFixture.X, "40", "50000");

        // 미배정 10주를 빼고도 30주를 더 줄여야 한다.
        JsonNode impact = s.client().post("/transactions/previews", sale).data().path("allocationImpacts").get(0);
        assertDecimal(impact.path("unallocatedQuantity"), "10");
        assertDecimal(impact.path("decrease"), "40");
        assertDecimal(impact.path("remainingReduction"), "30");
        ApiClient.Response refused = record(s.client(), sale);
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.errorCode()).isEqualTo("ALLOCATION_EXCEEDED");
        assertDecimal(refused.body().path("error").path("details").path("shortfall"), "30");
        assertThat(record(s.client(), withReductions(sale, Map.of(inA, "41"))).status()).isEqualTo(400);
        assertThat(record(s.client(), withReductions(sale, Map.of(inB, "31"))).status()).isEqualTo(400);
        assertThat(record(s.client(), withReductions(
                                LedgerFixture.sell(s.account(), LedgerFixture.X, "5", "50000"),
                                Map.of(UUID.randomUUID().toString(), "5")))
                        .status())
                .isEqualTo(400);
        // 거부된 매도는 아무것도 바꾸지 않는다.
        assertDecimal(asset(s.client(), s.slotX()).path("quantity"), "100");
        assertDecimal(holdingOf(s.client(), s.b(), s.slotX()).path("quantity"), "30");

        // B에서 30주를 다 팔고 A에서 5주, 나머지 5주는 미배정에서.
        ApiClient.Response sold = record(s.client(), withReductions(sale, Map.of(inA, "5", inB, "30")));
        assertThat(sold.status()).as(sold.body().toString()).isEqualTo(201);
        assertDecimal(holdingOf(s.client(), s.a(), s.slotX()).path("quantity"), "55");
        assertThat(detail(s.client(), s.b()).path("holdings")).isEmpty();
        assertDecimal(asset(s.client(), s.slotX()).path("unallocatedQuantity"), "5");
        worker.drain();
        assertThat(detail(s.client(), s.b()).path("portfolio").path("valuation").path("recalculationPending").asBoolean())
                .isFalse();
    }

    @Test
    void at88_cashSharesAndCorrectionsFollowTheSameRule() {
        Split s = split();
        // 현금 500만 원 중 400만 원을 A에 배정한다.
        assertThat(allocatePart(s.client(), s.a(), s.cash(), "4000000").status()).isEqualTo(201);
        Map<String, Object> buy = LedgerFixture.buy(s.account(), LedgerFixture.Y, "10", "150000");
        assertThat(record(s.client(), buy).errorCode()).isEqualTo("ALLOCATION_EXCEEDED");
        String cashInA = activeAllocation(s.client(), List.of(s.a()), s.cash()).path("allocationId").asString();
        ApiClient.Response bought = record(s.client(), withReductions(buy, Map.of(cashInA, "500000")));
        assertThat(bought.status()).as(bought.body().toString()).isEqualTo(201);
        assertDecimal(holdingOf(s.client(), s.a(), s.cash()).path("quantity"), "3500000");

        // 거래를 지워 보유가 배정보다 적어지면 거부하고, 배정을 먼저 줄이면 된다.
        JsonNode purchase = null;
        for (JsonNode entry : s.client().get("/transactions?entryType=BUY").data().path("items")) {
            if (entry.path("instrumentId").asString().equals(LedgerFixture.X.toString())) {
                purchase = entry;
            }
        }
        String path = "/transactions/" + purchase.path("entryId").asString();
        Map<String, String> version = Map.of("If-Match", "\"v" + purchase.path("version").asInt() + "\"");
        assertThat(s.client().send("DELETE", path, null, version).errorCode()).isEqualTo("ALLOCATION_EXCEEDED");
        for (String portfolio : List.of(s.a(), s.b())) {
            JsonNode allocation = activeAllocation(s.client(), List.of(portfolio), s.slotX());
            assertThat(s.client().send("DELETE", "/allocations/" + allocation.path("allocationId").asString(), null,
                                    Map.of("If-Match", "\"v" + allocation.path("version").asInt() + "\""))
                            .status())
                    .isEqualTo(204);
        }
        ApiClient.Response deleted = s.client().send("DELETE", path, null, version);
        assertThat(deleted.status()).as(deleted.body().toString()).isLessThan(300);
    }

    private static Map<String, Object> into(Map<String, Object> transaction, String portfolioId, Boolean fixWhole) {
        Map<String, Object> body = new LinkedHashMap<>(transaction);
        body.put("portfolioId", portfolioId);
        if (fixWhole != null) {
            body.put("fixWholeAllocation", fixWhole);
        }
        return body;
    }

    @Test
    void at89_aPurchaseGoesStraightIntoTheChosenPortfolio() {
        Split s = split();
        Map<String, Object> five = LedgerFixture.buy(s.account(), LedgerFixture.X, "5", "50000");
        // 이미 있는 몫에는 더하고, 다른 몫과 미배정은 그대로다.
        String key = LedgerFixture.key();
        for (int i = 0; i < 2; i++) { // 같은 멱등키로 두 번 보내도 한 번만 담긴다.
            ApiClient.Response bought = s.client().send(
                    "POST", "/transactions", into(five, s.a(), null), Map.of("Idempotency-Key", key));
            assertThat(bought.status()).as(bought.body().toString()).isEqualTo(201);
        }
        assertDecimal(holdingOf(s.client(), s.a(), s.slotX()).path("quantity"), "65");
        assertDecimal(holdingOf(s.client(), s.b(), s.slotX()).path("quantity"), "30");
        assertDecimal(asset(s.client(), s.slotX()).path("unallocatedQuantity"), "10");

        // 몫을 105로 맞춘다: 지금 65에 미배정 10을 쓰고 모자란 30만 산다.
        JsonNode inA = activeAllocation(s.client(), List.of(s.a()), s.slotX());
        ApiClient.Response exceeded = changeAllocation(s.client(), inA, Map.of("quantity", "105"));
        assertDecimal(exceeded.body().path("error").path("details").path("shortfall"), "30");
        Map<String, Object> thirty =
                into(LedgerFixture.buy(s.account(), LedgerFixture.X, "30", "50000"), s.a(), null);
        thirty.put("portfolioQuantity", "106");
        assertThat(record(s.client(), thirty).errorCode()).isEqualTo("ALLOCATION_EXCEEDED");
        thirty.put("portfolioQuantity", "105");
        assertThat(record(s.client(), thirty).status()).isEqualTo(201);
        assertDecimal(holdingOf(s.client(), s.a(), s.slotX()).path("quantity"), "105");
        assertDecimal(asset(s.client(), s.slotX()).path("unallocatedQuantity"), "0");
        // 입금도 바로 담는다.
        assertThat(record(s.client(), into(LedgerFixture.cashIn(s.account(), "70000"), s.a(), null)).status())
                .isEqualTo(201);
        assertDecimal(holdingOf(s.client(), s.a(), s.cash()).path("quantity"), "70000");

        // 처음 사는 종목, 현금이 모자라 입금을 함께 기록하는 매수.
        Map<String, Object> first = into(LedgerFixture.buy(s.account(), LedgerFixture.Y, "100", "150000"), s.b(), null);
        first.put("depositShortfall", true);
        first.put("allocationReductions", List.of(Map.of(
                "allocationId",
                activeAllocation(s.client(), List.of(s.a()), s.cash()).path("allocationId").asString(),
                "quantity", "70000")));
        ApiClient.Response firstBuy = record(s.client(), first);
        assertThat(firstBuy.status()).as(firstBuy.body().toString()).isEqualTo(201);
        String slotY = slots(s.client()).get(key(LedgerFixture.Y));
        assertDecimal(holdingOf(s.client(), s.b(), slotY).path("quantity"), "100");
        worker.drain();
        assertThat(detail(s.client(), s.b()).path("portfolio").path("valuation").path("recalculationPending").asBoolean())
                .isFalse();

        // 매수가 아니거나, 남의 포트폴리오이거나, 보관된 포트폴리오면 거래도 남지 않는다.
        assertThat(record(s.client(), into(LedgerFixture.sell(s.account(), LedgerFixture.X, "1", "50000"), s.a(), null))
                        .status())
                .isEqualTo(400);
        ApiClient stranger = loggedIn(verifiedUser());
        String foreign = createPortfolio(stranger, "남의 것");
        assertThat(record(s.client(), into(five, foreign, true)).status()).isEqualTo(404);
        assertDecimal(asset(s.client(), s.slotX()).path("quantity"), "135");
        assertThat(stranger.get("/portfolios/" + foreign + "/allocations").data().path("items")).isEmpty();
    }

    @Test
    void at95_theMissingPartCanBeBoughtInAnotherAccount() {
        ApiClient client = loggedIn(verifiedUser());
        String first = LedgerFixture.createAccount(client, "하나");
        String second = LedgerFixture.createAccount(client, "둘");
        String portfolio = createPortfolio(client, "두 계좌");
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(first, LedgerFixture.X, "10", "40000")));
        String slotFirst = slots(client).get(key(LedgerFixture.X));
        assertThat(allocatePart(client, portfolio, slotFirst, "4").status()).isEqualTo(201);

        // 12주를 담으려는데 첫 계좌에는 10주뿐이다. 모자란 2주를 둘째 계좌에서 산다.
        Map<String, Object> buy =
                into(noCash(LedgerFixture.buy(second, LedgerFixture.X, "2", "50000")), portfolio, null);
        buy.put("portfolioRestAccountId", first);
        assertThat(record(client, buy).status()).isEqualTo(400); // 담을 수량이 없다.
        buy.put("portfolioQuantity", "1");
        assertThat(record(client, buy).status()).isEqualTo(400); // 산 수량보다 적다.
        buy.put("portfolioQuantity", "13");
        assertThat(record(client, buy).errorCode()).isEqualTo("ALLOCATION_EXCEEDED");
        // 거절되면 매수도 남지 않는다.
        assertThat(client.get("/accounts/" + second).data().path("holdings")).isEmpty();
        assertDecimal(holdingOf(client, portfolio, slotFirst).path("quantity"), "4");

        buy.put("portfolioQuantity", "12");
        ApiClient.Response bought = record(client, buy);
        assertThat(bought.status()).as(bought.body().toString()).isEqualTo(201);
        assertDecimal(holdingOf(client, portfolio, slotFirst).path("quantity"), "10");
        String slotSecond = client.get("/accounts/" + second).data().path("holdings").get(0).path("assetSlotId").asString();
        assertDecimal(holdingOf(client, portfolio, slotSecond).path("quantity"), "2");
        // 가진 10주는 자산의 평단가 40,000, 산 2주는 50,000으로 담는다.
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "41666.6666666667");

        // 첫 계좌에서 담을 것이 없으면 산 만큼만 더한다.
        Map<String, Object> only =
                into(noCash(LedgerFixture.buy(second, LedgerFixture.Y, "3", "50000")), portfolio, null);
        only.put("portfolioQuantity", "3");
        only.put("portfolioRestAccountId", first);
        assertThat(record(client, only).status()).isEqualTo(201);
        assertThat(client.get("/accounts/" + first).data().path("holdings")).hasSize(1);

        // 남의 계좌는 쓸 수 없다.
        String foreign = LedgerFixture.createAccount(loggedIn(verifiedUser()), "남의 계좌");
        only.put("portfolioRestAccountId", foreign);
        assertThat(record(client, only).status()).isEqualTo(404);
    }

    @Test
    void at97_changingAShareTellsWhetherToAllocateSellOrBuy() {
        ApiClient client = loggedIn(verifiedUser());
        String account = LedgerFixture.createAccount(client, "하나");
        String second = LedgerFixture.createAccount(client, "둘");
        String portfolio = createPortfolio(client, "장기");
        String other = createPortfolio(client, "단기");
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(account, LedgerFixture.X, "100", "50000")));
        String slot = slots(client).get(key(LedgerFixture.X));
        assertThat(allocatePart(client, portfolio, slot, "60").status()).isEqualTo(201);
        assertThat(allocatePart(client, other, slot, "30").status()).isEqualTo(201);

        // 미배정 10주까지는 사지 않고 담는다. 그보다 많으면 넘는 만큼만 모자란다.
        assertShare(sharePreview(client, portfolio, slot, "70"), "60", "10", "10", "0", "0");
        assertShare(sharePreview(client, portfolio, slot, "75"), "60", "10", "15", "0", "5");
        assertShare(sharePreview(client, portfolio, slot, "45"), "60", "10", "0", "15", "0");
        assertShare(sharePreview(client, portfolio, slot, "0"), "60", "10", "0", "60", "0");
        for (String bad : List.of("-1", "0.5", "abc")) {
            assertThat(previewResponse(client, portfolio, slot, bad).status()).as(bad).isEqualTo(400);
        }
        assertThat(previewResponse(loggedIn(verifiedUser()), portfolio, slot, "1").status()).isEqualTo(404);
        assertDecimal(holdingOf(client, portfolio, slot).path("quantity"), "60"); // 미리보기는 아무것도 바꾸지 않는다.

        // 줄이는 만큼 그 계좌에서 팔면 이 포트폴리오의 몫만 줄고, 몫보다 많이 팔 수는 없다.
        JsonNode down = sharePreview(client, portfolio, slot, "45");
        Map<String, Object> sale = noCash(LedgerFixture.buy(account, LedgerFixture.X, down.path("decrease").asString(), "50000"));
        sale.put("entryType", "SELL");
        String allocation = down.path("allocationId").asString();
        assertThat(record(client, withReductions(sale, Map.of(allocation, "15"))).status()).isEqualTo(201);
        assertDecimal(holdingOf(client, portfolio, slot).path("quantity"), "45");
        assertDecimal(holdingOf(client, other, slot).path("quantity"), "30");
        assertDecimal(asset(client, slot).path("unallocatedQuantity"), "10");
        sale.put("quantity", "46");
        assertThat(record(client, withReductions(sale, Map.of(
                sharePreview(client, portfolio, slot, "0").path("allocationId").asString(), "46"))).status()).isEqualTo(400);

        // 같은 종목은 계좌를 합친 수량을 함께 준다. 전량 배정은 가진 만큼이 몫이다.
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(second, LedgerFixture.X, "5", "50000")));
        String slotSecond = client.get("/accounts/" + second).data().path("holdings").get(0).path("assetSlotId").asString();
        assertShare(sharePreview(client, portfolio, slotSecond, "3"), "0", "5", "3", "0", "0");
        assertThat(client.send("POST", "/portfolios/" + portfolio + "/allocations", Map.of("assetSlotIds", List.of(slotSecond)),
                Map.of("Idempotency-Key", LedgerFixture.key())).status()).isEqualTo(201);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("quantity"), "50");
        JsonNode whole = sharePreview(client, portfolio, slotSecond, "2");
        assertThat(whole.path("whole").asBoolean()).isTrue();
        assertShare(whole, "5", "0", "0", "3", "0");
        // 다른 포트폴리오에 전량 배정된 자산은 남는 것이 없다.
        assertShare(sharePreview(client, other, slotSecond, "2"), "0", "0", "2", "0", "2");
    }

    private static ApiClient.Response previewResponse(ApiClient client, String portfolioId, String slotId, String quantity) {
        return client.post("/portfolios/" + portfolioId + "/allocations/previews",
                Map.of("assetSlotId", slotId, "quantity", quantity));
    }

    private static JsonNode sharePreview(ApiClient client, String portfolioId, String slotId, String quantity) {
        ApiClient.Response response = previewResponse(client, portfolioId, slotId, quantity);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        return response.data();
    }

    private static void assertShare(
            JsonNode preview, String current, String unallocated, String increase, String decrease, String shortfall) {
        assertDecimal(preview.path("currentQuantity"), current);
        assertDecimal(preview.path("unallocatedQuantity"), unallocated);
        assertDecimal(preview.path("increase"), increase);
        assertDecimal(preview.path("decrease"), decrease);
        assertDecimal(preview.path("shortfall"), shortfall);
    }

    @Test
    void at91_missingForeignCashIsShownInItsCurrencyWithTheRate() {
        ApiClient client = loggedIn(verifiedUser());
        String account = LedgerFixture.createAccount(client, "해외");
        Map<String, Object> buy = LedgerFixture.buy(account, LedgerFixture.US, "10", "100");
        JsonNode before = client.post("/transactions/previews", buy).data();
        assertDecimal(before.path("cashShortfall"), "1000");
        assertThat(before.path("fxRate").isNull()).isTrue();
        assertThat(before.path("cashNeededKrw").isNull()).isTrue();

        // 보유하지 않은 미국 종목의 현재가를 받으면 환율도 함께 온다.
        client.post("/market-data/refreshes", Map.of(
                "scope", "INSTRUMENT", "targetId", LedgerFixture.US.toString(), "trigger", "PAGE_OPEN"));
        worker.drain();
        JsonNode after = client.post("/transactions/previews", buy).data();
        assertThat(after.path("cashCurrency").asString()).isEqualTo("USD");
        assertDecimal(after.path("fxRate"), "1400");
        assertDecimal(after.path("cashNeededKrw"), "1400000");
        assertThat(after.path("fxRateAsOf").isNull()).isFalse();
        assertDecimal(client.post("/transactions/previews", Map.of(
                        "accountId", account, "entryType", "CASH_IN", "tradeDate", buy.get("tradeDate"),
                        "currency", "USD", "cashAmount", "500")).data().path("cashNeededKrw"), "700000");
    }

    /** 시계가 멈춰 있어 같은 날 거래는 입력 순서를 알 수 없다. 순서가 중요한 테스트는 날짜를 나눈다. */
    private static Map<String, Object> on(String date, Map<String, Object> trade) {
        Map<String, Object> body = noCash(trade);
        body.put("tradeDate", date);
        return body;
    }

    private static JsonNode itemOf(ApiClient client, String portfolioId, UUID instrument) {
        return items(detail(client, portfolioId)).get(key(instrument));
    }

    private static Map<String, Object> noCash(Map<String, Object> trade) {
        Map<String, Object> body = new LinkedHashMap<>(trade);
        body.put("affectsCash", false);
        return body;
    }

    @Test
    void at92_returnsCompareWithTheCostThePortfolioTookTheAssetAt() {
        ApiClient client = loggedIn(verifiedUser());
        String account = LedgerFixture.createAccount(client, "계좌");
        String portfolio = createPortfolio(client, "나눠 담기");
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(account, LedgerFixture.X, "10", "40000")));
        String slotX = slots(client).get(key(LedgerFixture.X));

        // 가진 자산은 자산의 평균 단가로 담는다. 시세가 없으면 수익률도 없다.
        assertThat(allocatePart(client, portfolio, slotX, "4").status()).isEqualTo(201);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "40000");
        assertThat(itemOf(client, portfolio, LedgerFixture.X).path("returnPct").isNull()).isTrue();
        // 현재가도 시세를 받기 전에는 없고, 받은 뒤에는 상장 통화의 가격이다.
        assertThat(itemOf(client, portfolio, LedgerFixture.X).path("price").isNull()).isTrue();
        refreshPrices(client, portfolio);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("price"), "50000");
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("returnPct"), "25");

        // 12주로 맞춘다: 남아 있던 6주는 평균 단가 40,000, 모자라 산 2주는 산 단가 50,000.
        Map<String, Object> buy =
                into(noCash(LedgerFixture.buy(account, LedgerFixture.X, "2", "50000")), portfolio, null);
        buy.put("portfolioQuantity", "12");
        assertThat(record(client, buy).status()).isEqualTo(201);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "41666.6666666667");
        JsonNode valuation = detail(client, portfolio).path("portfolio").path("valuation");
        assertDecimal(valuation.path("returnPct"), "20");
        assertThat(new BigDecimal(valuation.path("profitKrw").asString()).setScale(2, java.math.RoundingMode.HALF_UP))
                .isEqualByComparingTo("100000");

        // 줄여도 담은 단가는 그대로다.
        assertThat(changeAllocation(client, activeAllocation(client, List.of(portfolio), slotX), Map.of("quantity", "3"))
                .status()).isEqualTo(200);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "41666.6666666667");

        // 달러 종목은 달러 기준이고, 전체는 매입과 평가를 같은 환율로 바꾼다. 단가를 모르는 종목은 빼고 알린다.
        LedgerFixture.recordOk(client, into(
                noCash(LedgerFixture.buy(account, LedgerFixture.US, "10", "80")), portfolio, null));
        LedgerFixture.recordOk(client, LedgerFixture.entry(account, "OPENING_POSITION", Map.of(
                "instrumentId", LedgerFixture.Y.toString(), "currency", "KRW", "quantity", "1")));
        allocateOk(client, portfolio, List.of(slots(client).get(key(LedgerFixture.Y))));
        refreshPrices(client, portfolio);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.US).path("returnPct"), "25");
        valuation = detail(client, portfolio).path("portfolio").path("valuation");
        // 매입 125,000 + 1,120,000, 손익 25,000 + 280,000
        assertThat(new BigDecimal(valuation.path("returnPct").asString()).setScale(2, java.math.RoundingMode.HALF_UP))
                .isEqualByComparingTo("24.50");
        assertThat(valuation.path("returnExcludedCount").asInt()).isEqualTo(1);
        assertThat(itemOf(client, portfolio, LedgerFixture.Y).path("returnPct").isNull()).isTrue();
    }

    @Test
    void at94_assetsShowTheirOwnAverageCostAndReturn() {
        ApiClient client = loggedIn(verifiedUser());
        String first = LedgerFixture.createAccount(client, "하나");
        String second = LedgerFixture.createAccount(client, "둘");
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(first, LedgerFixture.X, "10", "40000")));
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(second, LedgerFixture.X, "30", "20000")));
        LedgerFixture.recordOk(client, noCash(LedgerFixture.buy(first, LedgerFixture.US, "10", "80")));
        LedgerFixture.recordOk(client, LedgerFixture.cashIn(first, "1000"));
        assertThat(client.get("/assets").data().path("items").get(0).path("returnPct").isNull()).isTrue();
        client.post("/market-data/refreshes", Map.of("scope", "ASSETS", "trigger", "PAGE_OPEN"));
        worker.drain();

        Map<String, JsonNode> byName = new LinkedHashMap<>();
        for (JsonNode item : client.get("/assets").data().path("items")) {
            byName.put(item.path("accountName").asString() + ":" + item.path("symbol").asString(""), item);
        }
        assertDecimal(byName.get("하나:KHX").path("averageCost"), "40000");
        assertDecimal(byName.get("하나:KHX").path("returnPct"), "25");
        assertDecimal(byName.get("둘:KHX").path("returnPct"), "150");
        assertDecimal(byName.get("하나:KHUS").path("returnPct"), "25");
        assertThat(byName.get("하나:").path("returnPct").isNull()).isTrue();

        // 종목별 보기는 계좌를 합친 평균 단가로 계산한다: (400,000 + 600,000) / 40 = 25,000
        for (JsonNode group : client.get("/assets?view=INSTRUMENT").data().path("instruments")) {
            if (group.path("symbol").asString("").equals("KHX")) {
                assertDecimal(group.path("averageCost"), "25000");
                assertDecimal(group.path("returnPct"), "100");
            }
        }
    }

    @Test
    void at92_aWholeAllocationFollowsPurchasesAndCorrections() {
        ApiClient client = loggedIn(verifiedUser());
        String account = LedgerFixture.createAccount(client, "계좌");
        String portfolio = createPortfolio(client, "전량");
        LedgerFixture.recordOk(client, on("2026-01-01", LedgerFixture.buy(account, LedgerFixture.X, "10", "25000")));
        allocateOk(client, portfolio, List.of(slots(client).get(key(LedgerFixture.X))));
        refreshPrices(client, portfolio);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("returnPct"), "100");

        // 더 사면 산 단가가 섞이고, 팔아도 담은 단가는 그대로다.
        LedgerFixture.recordOk(client, on("2026-01-02", LedgerFixture.buy(account, LedgerFixture.X, "10", "75000")));
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "50000");
        LedgerFixture.recordOk(client, on("2026-01-03", LedgerFixture.sell(account, LedgerFixture.X, "20", "50000")));

        // 다 판 뒤 다시 사면 예전 단가가 섞이지 않는다.
        ApiClient.Response rebuy = LedgerFixture.recordOk(
                client, on("2026-01-04", LedgerFixture.buy(account, LedgerFixture.X, "5", "40000")));
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "40000");

        // 산 단가를 정정하면 자산의 평균 단가로 다시 맞춘다. 이동평균이라 다 판 예전 매수는 섞이지 않는다(AT-93).
        Map<String, Object> corrected = on("2026-01-04", LedgerFixture.buy(account, LedgerFixture.X, "5", "40000.5"));
        String path = "/transactions/" + rebuy.data().path("transaction").path("entryId").asString();
        ApiClient.Response response =
                client.send("PATCH", path, corrected, Map.of("If-Match", rebuy.etag()));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        assertDecimal(itemOf(client, portfolio, LedgerFixture.X).path("averageCost"), "40000.5");
        // 목록에도 같은 전체 수익률이 나온다.
        JsonNode listed = client.get("/portfolios").data().path("items").get(0).path("valuation");
        assertThat(listed.path("returnPct").asString()).startsWith("24.99");
    }

    @Test
    void at90_anotherPortfoliosWholeAllocationIsFixedOnlyWithConsent() {
        Fixture f = fixture();
        String slotX = f.slotByKey().get(key(LedgerFixture.X));
        String other = createPortfolio(f.client(), "새 목적");
        Map<String, Object> buy = LedgerFixture.buy(f.account1(), LedgerFixture.X, "10", "60000");
        buy = new LinkedHashMap<>(buy);
        buy.put("affectsCash", false);

        ApiClient.Response refused = record(f.client(), into(buy, other, null));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.errorCode()).isEqualTo("ALLOCATION_CONFLICT");
        assertThat(refused.body().path("error").path("details").path("portfolioId").asString())
                .isEqualTo(f.portfolioId());
        assertDecimal(asset(f.client(), slotX).path("quantity"), "90");

        ApiClient.Response bought = record(f.client(), into(buy, other, true));
        assertThat(bought.status()).as(bought.body().toString()).isEqualTo(201);
        assertDecimal(holdingOf(f.client(), f.portfolioId(), slotX).path("quantity"), "90");
        assertDecimal(holdingOf(f.client(), other, slotX).path("quantity"), "10");
        assertDecimal(asset(f.client(), slotX).path("unallocatedQuantity"), "0");
        // 고정된 쪽은 원래 단가를 지키고, 새로 담은 쪽은 산 단가다(AT-92).
        assertDecimal(items(detail(f.client(), f.portfolioId())).get(key(LedgerFixture.X)).path("averageCost"), "50000");
        assertDecimal(items(detail(f.client(), other)).get(key(LedgerFixture.X)).path("averageCost"), "60000");

        // 담을 포트폴리오에 전량 배정돼 있으면 전량 그대로 둔다.
        String slotY = f.slotByKey().get(key(LedgerFixture.Y));
        String accountY = asset(f.client(), slotY).path("accountId").asString();
        Map<String, Object> more = new LinkedHashMap<>(LedgerFixture.buy(accountY, LedgerFixture.Y, "1", "50000"));
        more.put("affectsCash", false);
        assertThat(record(f.client(), into(more, f.portfolioId(), null)).status()).isEqualTo(201);
        assertThat(asset(f.client(), slotY).path("allocations").get(0).path("quantity").isNull()).isTrue();
    }

    @Test
    void at17_allocationSurvivesZeroQuantityAndRebuy() {
        Fixture f = fixture();
        String slotX = f.slotByKey().get(key(LedgerFixture.X));
        String allocationId =
                activeAllocation(f.client(), List.of(f.portfolioId()), slotX).path("allocationId").asString();

        LedgerFixture.recordOk(f.client(), LedgerFixture.sell(f.account1(), LedgerFixture.X, "90", "50000"));
        // 0주가 돼도 배정은 유지된다.
        assertThat(activeAllocation(f.client(), List.of(f.portfolioId()), slotX).path("allocationId").asString())
                .isEqualTo(allocationId);
        LedgerFixture.recordOk(f.client(), LedgerFixture.buy(f.account1(), LedgerFixture.X, "10", "50000"));

        // 다시 사면 같은 포트폴리오에 수량 전체가 들어간다(전량 배정).
        assertThat(activeAllocation(f.client(), List.of(f.portfolioId()), slotX).path("allocationId").asString())
                .isEqualTo(allocationId);
        JsonNode detail = detail(f.client(), f.portfolioId());
        JsonNode holdingX = null;
        for (JsonNode holding : detail.path("holdings")) {
            if (holding.path("assetSlotId").asString().equals(slotX)) {
                holdingX = holding;
            }
        }
        assertDecimal(holdingX.path("quantity"), "10");
        assertDecimal(holdingX.path("valueKrw"), "500000");
        // 거래가 재계산 요청을 남겼다.
        assertThat(detail.path("portfolio").path("valuation").path("recalculationPending").asBoolean()).isTrue();
        assertThat(worker.drain()).isGreaterThan(0);
        assertThat(detail(f.client(), f.portfolioId()).path("portfolio").path("valuation")
                        .path("recalculationPending").asBoolean())
                .isFalse();
    }

    @Test
    void archivingEndsAllocationsAndMakesThePortfolioReadOnly() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        String etag = f.client().get("/portfolios/" + f.portfolioId()).etag();

        // 이름·설명 변경은 계획 버전을 만들지 않는다.
        ApiClient.Response renamed = f.client().send(
                "PATCH", "/portfolios/" + f.portfolioId(), Map.of("name", "새 이름", "description", "설명"),
                Map.of("If-Match", etag));
        assertThat(renamed.status()).as(renamed.body().toString()).isEqualTo(200);
        assertThat(renamed.data().path("name").asString()).isEqualTo("새 이름");
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items")).hasSize(1);
        // 예전 ETag로는 바꿀 수 없다.
        assertThat(f.client().send("PATCH", "/portfolios/" + f.portfolioId(), Map.of("name", "x"),
                                Map.of("If-Match", etag))
                        .status())
                .isEqualTo(412);

        ApiClient.Response archived = f.client().send(
                "PATCH", "/portfolios/" + f.portfolioId(), Map.of("status", "ARCHIVED"),
                Map.of("If-Match", renamed.etag(), "Idempotency-Key", LedgerFixture.key()));
        assertThat(archived.status()).as(archived.body().toString()).isEqualTo(200);
        assertThat(archived.data().path("status").asString()).isEqualTo("ARCHIVED");

        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/allocations?active=true").data().path("items"))
                .isEmpty();
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/allocations").data().path("items")).hasSize(4);
        // 읽기 전용.
        assertThat(allocate(f.client(), f.portfolioId(), List.of(f.slotByKey().get(key(LedgerFixture.X))))
                        .errorCode())
                .isEqualTo("PORTFOLIO_ARCHIVED");
        ApiClient.Response draft = saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "제목", "본문", "다시 씁니다");
        assertThat(draft.status()).isEqualTo(409);
        assertThat(draft.errorCode()).isEqualTo("PORTFOLIO_ARCHIVED");
        // 계획과 리포트는 계속 읽을 수 있다.
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report").status()).isEqualTo(200);
        // 풀려난 슬롯은 다른 포트폴리오에 배정할 수 있다.
        allocateOk(f.client(), createPortfolio(f.client(), "새 포트폴리오"),
                List.of(f.slotByKey().get(key(LedgerFixture.X))));
    }

    @Test
    void portfolioLimitIsTwentyNotCountingArchived() {
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String first = null;
        for (int i = 0; i < 20; i++) {
            String id = createPortfolio(client, "포트폴리오 " + i);
            first = first == null ? id : first;
        }
        ApiClient.Response rejected = client.send(
                "POST", "/portfolios", Map.of("name", "21번째"), Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(rejected.status()).isEqualTo(422);
        assertThat(rejected.errorCode()).isEqualTo("PORTFOLIO_LIMIT_EXCEEDED");

        String etag = client.get("/portfolios/" + first).etag();
        assertThat(client.send("PATCH", "/portfolios/" + first, Map.of("status", "ARCHIVED"),
                                Map.of("If-Match", etag, "Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(200);
        createPortfolio(client, "보관 후 21번째");

        // 이름 규칙.
        for (Object bad : new Object[] {"", "   ", "가".repeat(61)}) {
            assertThat(client.send("POST", "/portfolios", Map.of("name", bad),
                                    Map.of("Idempotency-Key", LedgerFixture.key()))
                            .status())
                    .isEqualTo(400);
        }
    }

    @Test
    void archivingAnAccountEndsItsAllocationsAndUnarchivingDoesNotRestoreThem() {
        Fixture f = fixture();
        String etag = f.client().get("/accounts/" + f.account1()).etag();

        ApiClient.Response archived = f.client().send(
                "PATCH", "/accounts/" + f.account1(), Map.of("status", "ARCHIVED"), Map.of("If-Match", etag));
        assertThat(archived.status()).as(archived.body().toString()).isEqualTo(200);

        // 계좌1의 X·Z 배정이 끝났다. 계좌2의 Y·현금은 남는다.
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/allocations?active=true").data().path("items"))
                .hasSize(2);
        assertDecimal(detail(f.client(), f.portfolioId()).path("portfolio").path("valuation").path("totalValueKrw"),
                "3500000");
        // 보관된 계좌의 자산은 배정할 수 없다.
        assertThat(allocate(f.client(), f.portfolioId(), List.of(f.slotByKey().get(key(LedgerFixture.X))))
                        .errorCode())
                .isEqualTo("ACCOUNT_ARCHIVED");

        ApiClient.Response restored = f.client().send(
                "PATCH", "/accounts/" + f.account1(), Map.of("status", "ACTIVE"),
                Map.of("If-Match", archived.etag()));
        assertThat(restored.status()).isEqualTo(200);
        // 배정은 자동으로 돌아오지 않는다.
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/allocations?active=true").data().path("items"))
                .hasSize(2);
    }

    // --- 계획 ---

    @Test
    void at18_sumMustBeExactlyOneHundredToPublish() {
        Fixture f = fixture();
        for (String cashWeight : List.of("5", "10.000001")) {
            List<Map<String, Object>> targets = List.of(
                    target(key(LedgerFixture.X), "40"), target(key(LedgerFixture.Y), "30"),
                    target(key(LedgerFixture.Z), "20"), target(KEY_CASH, cashWeight));
            // 합계가 100이 아니어도 저장은 된다.
            ApiClient.Response saved = saveDraft(f.client(), f.portfolioId(), targets, "계획", "본문", null);
            assertThat(saved.status()).as(saved.body().toString()).isEqualTo(200);
            assertThat(new BigDecimal(saved.data().path("targetWeightSum").asString())).isNotEqualByComparingTo("100");

            ApiClient.Response rejected =
                    publish(f.client(), f.portfolioId(), saved.etag(), LedgerFixture.key());
            assertThat(rejected.status()).isEqualTo(422);
            assertThat(rejected.errorCode()).isEqualTo("TARGET_WEIGHT_SUM_INVALID");
        }
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items")).isEmpty();
        assertThat(detail(f.client(), f.portfolioId()).path("portfolio").path("status").asString()).isEqualTo("DRAFT");

        // 값 자체가 잘못되면 저장도 안 된다.
        for (String bad : List.of("-1", "100.5", "1.1234567", "1e2")) {
            assertThat(saveDraft(f.client(), f.portfolioId(), List.of(target(KEY_CASH, bad)), "계획", "본문", null)
                            .status())
                    .as(bad)
                    .isEqualTo(400);
        }
        // 같은 항목 두 번, 카탈로그에 없는 종목.
        assertThat(saveDraft(f.client(), f.portfolioId(), List.of(target(KEY_CASH, "50"), target(KEY_CASH, "50")),
                                "계획", "본문", null)
                        .status())
                .isEqualTo(400);
        assertThat(saveDraft(f.client(), f.portfolioId(),
                                List.of(target("SECURITY:" + UUID.randomUUID(), "100")), "계획", "본문", null)
                        .status())
                .isEqualTo(400);
    }

    @Test
    void at23_versionsAreKeptAndRestoreOnlyFillsTheDraft() {
        Fixture f = fixture();
        int v1 = publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "첫 계획", "## 가설\n처음 생각", null);
        assertThat(v1).isEqualTo(1);

        // 이후 발행에는 변경 사유(5자 이상)가 필요하다.
        ApiClient.Response noReason = saveDraft(
                f.client(), f.portfolioId(), fixtureTargets(), "둘째 계획", "## 가설\n바뀐 생각", "짧다");
        assertThat(publish(f.client(), f.portfolioId(), noReason.etag(), LedgerFixture.key()).status())
                .isEqualTo(400);
        // Markdown만 바꿔도 새 버전이다.
        int v2 = publishPlan(
                f.client(), f.portfolioId(),
                List.of(target(key(LedgerFixture.X), "45"), target(key(LedgerFixture.Y), "25"),
                        target(key(LedgerFixture.Z), "20"), target(KEY_CASH, "10")),
                "둘째 계획", "## 가설\n바뀐 생각", "X 비중을 올립니다");
        assertThat(v2).isEqualTo(2);

        // 이전 버전은 그대로 보존된다.
        JsonNode first = f.client().get("/portfolios/" + f.portfolioId() + "/plans/1").data();
        assertThat(first.path("reportTitle").asString()).isEqualTo("첫 계획");
        assertThat(first.path("thesisMarkdown").asString()).isEqualTo("## 가설\n처음 생각");
        assertThat(first.path("changeReason").asString()).isEqualTo("최초 계획 수립");
        for (JsonNode target : first.path("targets")) {
            if (target.path("key").asString().equals(key(LedgerFixture.X))) {
                assertDecimal(target.path("targetWeightPct"), "40");
            }
        }
        JsonNode versions = f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items");
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).path("versionNumber").asInt()).isEqualTo(2);
        assertThat(versions.get(0).path("title").asString()).isEqualTo("둘째 계획");
        assertThat(versions.get(0).path("readingMinutes").asInt()).isEqualTo(1);
        // 현재 평가는 새 목표를 쓴다: X 목표 45 → 이탈 0.
        assertDecimal(items(detail(f.client(), f.portfolioId())).get(key(LedgerFixture.X)).path("driftPp"), "0");

        // 복원 = 받은 원문을 초안에 저장. 자동으로 발행되지 않는다.
        List<Map<String, Object>> restoredTargets = new ArrayList<>();
        for (JsonNode target : first.path("targets")) {
            restoredTargets.add(target(target.path("key").asString(), target.path("targetWeightPct").asString()));
        }
        ApiClient.Response restored = saveDraft(
                f.client(), f.portfolioId(), restoredTargets, first.path("reportTitle").asString(),
                first.path("thesisMarkdown").asString(), "처음 계획으로 되돌립니다");
        assertThat(restored.status()).isEqualTo(200);
        assertThat(restored.data().path("reportTitle").asString()).isEqualTo("첫 계획");
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items")).hasSize(2);
        assertThat(detail(f.client(), f.portfolioId()).path("portfolio").path("currentPlan").path("versionNumber")
                        .asInt())
                .isEqualTo(2);

        // 발행된 버전을 고치는 길은 없다.
        assertThat(f.client().send("PUT", "/portfolios/" + f.portfolioId() + "/plans/1", Map.of("reportTitle", "x"),
                                Map.of())
                        .status())
                .isIn(404, 405);
        assertThat(jdbc.sql("SELECT report_title FROM portfolio_plan_version WHERE portfolio_id = ? AND version_no = 1")
                        .param(UuidV7.toBytes(UUID.fromString(f.portfolioId())))
                        .query(String.class)
                        .single())
                .isEqualTo("첫 계획");
    }

    @Test
    void at24_concurrentPublishAndSaveHappenOnceOrFailWith412() throws Exception {
        Fixture f = fixture();
        ApiClient.Response saved = saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        String etag = saved.etag();
        ApiClient second = loggedIn(f.email());

        // 같은 초안을 두 곳에서 동시에 발행한다(멱등키는 다르다).
        List<ApiClient.Response> published = together(List.of(
                () -> publish(f.client(), f.portfolioId(), etag, LedgerFixture.key()),
                () -> publish(second, f.portfolioId(), etag, LedgerFixture.key())));
        assertThat(published.stream().map(ApiClient.Response::status))
                .as(published.toString())
                .containsExactlyInAnyOrder(201, 412);
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items")).hasSize(1);

        // 같은 초안을 두 곳에서 동시에 저장한다.
        String current = draftEtag(f.client(), f.portfolioId());
        Map<String, Object> body = Map.of("targets", fixtureTargets(), "reportTitle", "동시 저장");
        List<ApiClient.Response> saves = together(List.of(
                () -> f.client().send("PUT", "/portfolios/" + f.portfolioId() + "/plan-draft", body,
                        Map.of("If-Match", current)),
                () -> second.send("PUT", "/portfolios/" + f.portfolioId() + "/plan-draft", body,
                        Map.of("If-Match", current))));
        assertThat(saves.stream().map(ApiClient.Response::status)).containsExactlyInAnyOrder(200, 412);

        // 조건 없는 저장·발행은 428, 같은 멱등키의 재시도는 같은 결과를 돌려준다.
        assertThat(f.client().send("PUT", "/portfolios/" + f.portfolioId() + "/plan-draft", body, Map.of()).status())
                .isEqualTo(428);
        String retryKey = LedgerFixture.key();
        ApiClient.Response again = saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "둘째", "본문", "다시 발행합니다");
        ApiClient.Response firstTry = publish(f.client(), f.portfolioId(), again.etag(), retryKey);
        ApiClient.Response replay = publish(f.client(), f.portfolioId(), again.etag(), retryKey);
        assertThat(firstTry.status()).isEqualTo(201);
        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.data().path("planVersionId").asString())
                .isEqualTo(firstTry.data().path("planVersionId").asString());
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items")).hasSize(2);
    }

    // --- 리포트 뷰어 ---

    @Test
    void at68_reportViewerShowsThatVersionOnlyAndNeverCallsTheProvider() {
        Fixture f = fixture();
        String markdown = "# 큰 제목\n\n## 투자 목적\n장기 보유.\n\n### 세부\n내용\n\n## 핵심 가설\n성장.";
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "2026 장기 성장 계획", markdown, null);
        worker.adapter.resetRecording();

        ApiClient.Response response = f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report");

        assertThat(response.status()).as(response.body().toString()).isEqualTo(200);
        assertThat(response.etag()).isEqualTo("\"plan-v1\"");
        assertThat(response.header("Cache-Control")).contains("no-store").contains("private");
        JsonNode report = response.data();
        assertThat(report.path("title").asString()).isEqualTo("2026 장기 성장 계획");
        assertThat(report.path("summary").asString()).isEqualTo("요약");
        assertThat(report.path("portfolioName").asString()).isEqualTo("장기 성장");
        assertThat(report.path("versionNumber").asInt()).isEqualTo(1);
        assertThat(report.path("changeReason").asString()).isEqualTo("최초 계획 수립");
        assertThat(report.path("thesisMarkdown").asString()).isEqualTo(markdown);
        assertThat(report.path("readingMinutes").asInt()).isEqualTo(1);
        assertThat(report.path("previousVersionNumber").isNull()).isTrue();
        assertThat(report.path("nextVersionNumber").isNull()).isTrue();
        // '#'은 2단계로 낮추고, anchor는 순번이다.
        assertThat(report.path("outline")).hasSize(4);
        assertThat(report.path("outline").get(0).path("level").asInt()).isEqualTo(2);
        assertThat(report.path("outline").get(0).path("anchor").asString()).isEqualTo("sec-1");
        assertThat(report.path("outline").get(2).path("level").asInt()).isEqualTo(3);
        assertThat(report.path("outline").get(3).path("text").asString()).isEqualTo("핵심 가설");
        // 목표 표는 그 버전의 값이다.
        assertThat(report.path("targets")).hasSize(4);
        Map<String, JsonNode> targets = new LinkedHashMap<>();
        report.path("targets").forEach(target -> targets.put(target.path("key").asString(), target));
        assertDecimal(targets.get(key(LedgerFixture.X)).path("targetWeightPct"), "40");
        assertDecimal(targets.get(key(LedgerFixture.X)).path("tolerancePp"), "3");
        assertThat(targets.get(key(LedgerFixture.X)).path("label").asString()).isEqualTo("가상종목 X (KHX)");
        assertThat(targets.get(KEY_CASH).path("label").asString()).isEqualTo("현금 (KRW)");
        // 시세·평가액·현재 비중·이탈은 없다.
        String raw = response.body().toString();
        assertThat(raw).doesNotContain("valueKrw", "currentWeightPct", "driftPp", "priceSource", "totalValueKrw");

        // 이후 초안 수정과 새 발행에도 v1 리포트는 바뀌지 않는다.
        saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "고친 제목", "## 다른 본문", "초안만 고칩니다");
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report").data()).isEqualTo(report);
        publishPlan(
                f.client(), f.portfolioId(),
                List.of(target(key(LedgerFixture.X), "50"), target(key(LedgerFixture.Y), "20"),
                        target(key(LedgerFixture.Z), "20"), target(KEY_CASH, "10")),
                "둘째 계획", "## 다른 본문", "비중을 바꿉니다");
        JsonNode after = f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report").data();
        assertThat(after.path("title").asString()).isEqualTo("2026 장기 성장 계획");
        assertThat(after.path("thesisMarkdown").asString()).isEqualTo(markdown);
        assertThat(after.path("targets")).isEqualTo(report.path("targets"));
        assertThat(after.path("nextVersionNumber").asInt()).isEqualTo(2);
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans/2/report").data()
                        .path("previousVersionNumber").asInt())
                .isEqualTo(1);

        // 뷰어·초안·버전 조회는 시세 제공자를 부르지 않는다.
        assertThat(worker.adapter.priceCalls()).isEmpty();
        assertThat(worker.adapter.fxCalls()).isEmpty();
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans/9/report").status()).isEqualTo(404);
    }

    @Test
    void at69_publishingWithoutATitleIsRejected() {
        Fixture f = fixture();
        ApiClient.Response saved = saveDraft(f.client(), f.portfolioId(), fixtureTargets(), null, "본문", null);
        // 제목이 없어도 초안은 저장된다.
        assertThat(saved.status()).isEqualTo(200);

        ApiClient.Response rejected =
                publish(f.client(), f.portfolioId(), saved.etag(), LedgerFixture.key());

        assertThat(rejected.status()).isEqualTo(422);
        assertThat(rejected.errorCode()).isEqualTo("REPORT_INVALID");
        assertThat(rejected.body().path("error").path("details").has("reportTitle")).isTrue();
        assertThat(storage.keys()).noneMatch(objectKey -> objectKey.contains(f.portfolioId()));

        // 길이 규칙: 제목 120자, 요약 300자, 본문 50,000자.
        assertThat(saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "가".repeat(121), "본문", null).errorCode())
                .isEqualTo("REPORT_INVALID");
        assertThat(saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "제목", "가".repeat(50_001), null)
                        .errorCode())
                .isEqualTo("REPORT_INVALID");
        assertThat(saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "가".repeat(120), "가".repeat(50_000), null)
                        .status())
                .isEqualTo(200);
    }

    @Test
    void at70_otherUsersGet404AndHeadingsNeverBecomeIds() {
        Fixture f = fixture();
        String markdown = "## <script>alert(1)</script>\n\n## <img id=\"root\" name=\"body\">\n\n## sec-1\n";
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "<b>제목</b>", markdown, null);

        JsonNode report = f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report").data();
        for (JsonNode entry : report.path("outline")) {
            assertThat(entry.path("anchor").asString()).matches("sec-\\d+");
        }
        assertThat(report.path("outline").get(0).path("anchor").asString()).isEqualTo("sec-1");
        // 서버는 글자를 그대로 돌려준다. 화면이 글자로만 출력한다(HTML로 넣지 않는다).
        assertThat(report.path("title").asString()).isEqualTo("<b>제목</b>");

        ApiClient stranger = loggedIn(verifiedUser());
        String base = "/portfolios/" + f.portfolioId();
        for (String path : List.of(
                "", "/plans", "/plans/1", "/plans/1/report", "/plan-draft", "/allocations", "/reviews",
                "/snapshots")) {
            assertThat(stranger.get(base + path).status()).as(path).isEqualTo(404);
        }
        assertThat(stranger.send("PUT", base + "/plan-draft", Map.of("targets", List.of()),
                                Map.of("If-Match", "\"draft-v1\""))
                        .status())
                .isEqualTo(404);
        assertThat(publish(stranger, f.portfolioId(), "\"draft-v1\"", LedgerFixture.key()).status()).isEqualTo(404);
        // 남의 슬롯을 내 포트폴리오에 배정할 수 없다.
        String mine = createPortfolio(stranger, "내 것");
        assertThat(allocate(stranger, mine, List.of(f.slotByKey().get(key(LedgerFixture.X)))).status())
                .isEqualTo(404);
        // 남의 배정을 옮기거나 끝낼 수 없다.
        JsonNode allocation =
                activeAllocation(f.client(), List.of(f.portfolioId()), f.slotByKey().get(key(LedgerFixture.X)));
        assertThat(stranger.send("DELETE", "/allocations/" + allocation.path("allocationId").asString(), null,
                                Map.of("If-Match", "\"v0\""))
                        .status())
                .isEqualTo(404);
        // 로그인하지 않으면 401.
        assertThat(browser().get(base).status()).isEqualTo(401);
    }

    @Test
    void at77_storageFailureOnPublishCreatesNothingAndTheSameKeyCanRetry() {
        Fixture f = fixture();
        ApiClient.Response saved = saveDraft(f.client(), f.portfolioId(), fixtureTargets(), "계획", "## 본문", null);
        worker.drain();
        String idempotencyKey = LedgerFixture.key();
        storage.failNextPuts(1);

        ApiClient.Response failed = publish(f.client(), f.portfolioId(), saved.etag(), idempotencyKey);

        assertThat(failed.status()).isEqualTo(503);
        assertThat(failed.errorCode()).isEqualTo("REPORT_STORAGE_UNAVAILABLE");
        // 계획 버전도 재계산 요청도 생기지 않았다. 다른 기능은 계속 동작한다.
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans").data().path("items")).isEmpty();
        assertThat(worker.drain()).isZero();
        assertThat(detail(f.client(), f.portfolioId()).path("portfolio").path("status").asString()).isEqualTo("DRAFT");
        // 예약만 된 파일 기록은 PENDING으로 남아 정리 작업이 지운다.
        assertThat(jdbc.sql("SELECT COUNT(*) FROM report_object WHERE owner_user_id = ? AND status = 'PENDING'")
                        .param(UuidV7.toBytes(userId(f.email())))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        // 같은 멱등키로 다시 시도하면 성공한다.
        ApiClient.Response retried = publish(f.client(), f.portfolioId(), saved.etag(), idempotencyKey);
        assertThat(retried.status()).as(retried.body().toString()).isEqualTo(201);
        assertThat(retried.data().path("recalculationRequestId").isNull()).isFalse();
        assertThat(worker.drain()).isEqualTo(1);

        // 키에는 사용자·포트폴리오 정보가 없다.
        String objectKey = jdbc.sql("SELECT body_object_key FROM portfolio_plan_version WHERE portfolio_id = ?")
                .param(UuidV7.toBytes(UUID.fromString(f.portfolioId())))
                .query(String.class)
                .single();
        assertThat(objectKey).matches("reports/v1/plan/[0-9a-f-]{36}\\.md");
        assertThat(objectKey).doesNotContain(f.portfolioId()).doesNotContain(userId(f.email()).toString());
        assertThat(jdbc.sql("SELECT status FROM report_object WHERE object_key = ?")
                        .param(objectKey)
                        .query(String.class)
                        .single())
                .isEqualTo("ATTACHED");

        // 목록·상세·초안 조회는 저장소를 읽지 않는다.
        int getsBefore = storage.gets.get();
        f.client().get("/portfolios/" + f.portfolioId() + "/plans");
        f.client().get("/portfolios/" + f.portfolioId());
        f.client().get("/portfolios/" + f.portfolioId() + "/plan-draft");
        assertThat(storage.gets.get()).isEqualTo(getsBefore);

        // 저장소 장애 시 열람은 503, 다른 기능은 동작한다.
        storage.setUnavailable(true);
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report").status()).isEqualTo(503);
        assertThat(f.client().get("/portfolios/" + f.portfolioId()).status()).isEqualTo(200);
        storage.setUnavailable(false);

        // 해시가 다르면 500이고 본문을 주지 않는다.
        storage.tamper(objectKey, "바뀐 본문".getBytes(StandardCharsets.UTF_8));
        ApiClient.Response tampered = f.client().get("/portfolios/" + f.portfolioId() + "/plans/1/report");
        assertThat(tampered.status()).isEqualTo(500);
        assertThat(tampered.errorCode()).isEqualTo("REPORT_INTEGRITY_FAILED");
        assertThat(tampered.body().toString()).doesNotContain("바뀐 본문");
    }

    // --- 이력 ---

    @Test
    void at40_olderEvaluationCannotMoveThePointerBack() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        UUID portfolioId = UUID.fromString(f.portfolioId());
        UUID owner = userId(f.email());

        // 오래된 작업이 입력을 고정한다.
        Evaluation stale = evaluator.prepare(portfolioStore.findPortfolio(portfolioId, owner).orElseThrow());
        // 그 사이 거래가 들어오고 새 평가가 끝난다.
        LedgerFixture.recordOk(f.client(), LedgerFixture.cashIn(f.account2(), "1000000"));
        worker.drain();
        String latest = detail(f.client(), f.portfolioId()).path("portfolio").path("valuation").path("snapshotId")
                .asString();
        assertDecimal(detail(f.client(), f.portfolioId()).path("portfolio").path("valuation").path("totalValueKrw"),
                "11000000");

        // 오래된 작업이 뒤늦게 결과를 저장한다: 스냅샷은 남지만 포인터는 뒤로 가지 않는다.
        UUID staleSnapshot = evaluator.store(stale);

        assertThat(staleSnapshot.toString()).isNotEqualTo(latest);
        JsonNode valuation = detail(f.client(), f.portfolioId()).path("portfolio").path("valuation");
        assertThat(valuation.path("snapshotId").asString()).isEqualTo(latest);
        assertThat(valuation.path("recalculationPending").asBoolean()).isFalse();
        assertThat(UuidV7.fromBytes(jdbc.sql("SELECT current_snapshot_id FROM portfolio WHERE id = ?")
                        .param(UuidV7.toBytes(portfolioId))
                        .query(byte[].class)
                        .single()))
                .hasToString(latest);
        // 같은 입력을 다시 저장해도 스냅샷이 늘지 않는다.
        assertThat(evaluator.store(stale)).isEqualTo(staleSnapshot);
    }

    @Test
    void at58_pastSnapshotsKeepThePlanOfTheirTime_at45_missingHistoryIsRefused() {
        Instant beforeAnything = clock.instant();
        clock.advance(Duration.ofSeconds(5));
        Fixture f = fixture();
        UUID portfolioId = UUID.fromString(f.portfolioId());
        UUID owner = userId(f.email());
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "첫 계획", "본문", null);
        String firstSnapshot = detail(f.client(), f.portfolioId()).path("portfolio").path("valuation")
                .path("snapshotId").asString();
        String firstHash = snapshotHash(firstSnapshot);
        JsonNode firstDetail =
                f.client().get("/portfolios/" + f.portfolioId() + "/snapshots/" + firstSnapshot).data();
        clock.advance(Duration.ofSeconds(10));
        Instant underFirstPlan = clock.instant();
        clock.advance(Duration.ofSeconds(10));

        publishPlan(
                f.client(), f.portfolioId(),
                List.of(target(key(LedgerFixture.X), "45"), target(key(LedgerFixture.Y), "25"),
                        target(key(LedgerFixture.Z), "20"), target(KEY_CASH, "10")),
                "둘째 계획", "본문", "목표를 현재 비중에 맞춥니다");

        // 새 계획의 스냅샷이 생겼고, 이전 스냅샷은 그때 계획·값·해시 그대로다.
        JsonNode snapshots = f.client().get("/portfolios/" + f.portfolioId() + "/snapshots").data().path("items");
        assertThat(snapshots.get(0).path("planVersionNumber").asInt()).isEqualTo(2);
        assertThat(f.client().get("/portfolios/" + f.portfolioId() + "/snapshots/" + firstSnapshot).data())
                .isEqualTo(firstDetail);
        assertThat(firstDetail.path("snapshot").path("planVersionNumber").asInt()).isEqualTo(1);
        assertThat(snapshotHash(firstSnapshot)).isEqualTo(firstHash);
        Map<String, JsonNode> oldItems = items(firstDetail);
        assertDecimal(oldItems.get(key(LedgerFixture.X)).path("targetWeightPct"), "40");
        assertDecimal(oldItems.get(key(LedgerFixture.X)).path("driftPp"), "5");
        assertDecimal(oldItems.get(key(LedgerFixture.X)).path("tolerancePp"), "3");

        // 과거 시점 재계산은 그때 적용 중이던 계획(v1)을 쓰고, 현재 포인터를 건드리지 않는다.
        String pointerBefore = detail(f.client(), f.portfolioId()).path("portfolio").path("valuation")
                .path("snapshotId").asString();
        UUID historical = evaluator.recalculateAt(portfolioId, owner, underFirstPlan);
        JsonNode recalculated =
                f.client().get("/portfolios/" + f.portfolioId() + "/snapshots/" + historical).data();
        assertThat(recalculated.path("snapshot").path("planVersionNumber").asInt()).isEqualTo(1);
        assertDecimal(recalculated.path("snapshot").path("totalValueKrw"), "10000000");
        assertDecimal(items(recalculated).get(key(LedgerFixture.X)).path("driftPp"), "5");
        assertThat(detail(f.client(), f.portfolioId()).path("portfolio").path("valuation").path("snapshotId")
                        .asString())
                .isEqualTo(pointerBefore);

        // AT-45: 그때의 자료가 없으면 지금 가격으로 대신하지 않고 거절한다.
        assertThatThrownBy(() -> evaluator.recalculateAt(portfolioId, owner, beforeAnything))
                .isInstanceOfSatisfying(DomainException.class, e ->
                        assertThat(e.code()).isEqualTo(ErrorCode.HISTORICAL_INPUT_UNAVAILABLE));
        // 배정은 있었지만 가격을 아직 받지 않았던 시점.
        String email = verifiedUser();
        ApiClient client = loggedIn(email);
        String account = LedgerFixture.createAccount(client, "계좌");
        Map<String, Object> buy = new LinkedHashMap<>(LedgerFixture.buy(account, LedgerFixture.US, "1", "100"));
        buy.put("affectsCash", false);
        LedgerFixture.recordOk(client, buy);
        String noPrices = createPortfolio(client, "가격 없음");
        allocateOk(client, noPrices, List.of(slots(client).get(key(LedgerFixture.US))));
        jdbc.sql("DELETE FROM price_current WHERE instrument_id = ?").param(UuidV7.toBytes(LedgerFixture.US)).update();
        jdbc.sql("DELETE FROM price_snapshot WHERE instrument_id = ?").param(UuidV7.toBytes(LedgerFixture.US)).update();
        clock.advance(Duration.ofSeconds(5));
        Instant withoutPrice = clock.instant();
        clock.advance(Duration.ofSeconds(5));
        assertThatThrownBy(() -> evaluator.recalculateAt(UUID.fromString(noPrices), userId(email), withoutPrice))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.HISTORICAL_INPUT_UNAVAILABLE);
                    assertThat(e.details()).containsEntry("missing", "price");
                });
        // 남의 포트폴리오는 찾을 수 없다.
        assertThatThrownBy(() -> evaluator.recalculateAt(portfolioId, userId(email), underFirstPlan))
                .isInstanceOfSatisfying(DomainException.class, e ->
                        assertThat(e.code()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private String snapshotHash(String snapshotId) {
        return jdbc.sql("SELECT input_hash FROM portfolio_snapshot WHERE id = ?")
                .param(UuidV7.toBytes(UUID.fromString(snapshotId)))
                .query(String.class)
                .single();
    }

    @Test
    void at80_deletingAnAccountRedactsOnlySnapshotsThatContainedIt() {
        Fixture f = fixture();
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        // 계좌2의 자산만 가진 다른 포트폴리오.
        String other = createPortfolio(f.client(), "계좌2만");
        String cashSlot1 = f.slotByKey().get(f.account1() + ":" + KEY_CASH);
        worker.drain();
        // 계좌1의 0원 현금 슬롯은 어디에도 배정하지 않는다. 계좌2 자산을 옮겨 둘째 포트폴리오를 만든다.
        JsonNode yAllocation =
                activeAllocation(f.client(), List.of(f.portfolioId()), f.slotByKey().get(key(LedgerFixture.Y)));
        assertThat(cashSlot1).isNotNull();
        String mixedSnapshot = detail(f.client(), f.portfolioId()).path("portfolio").path("valuation")
                .path("snapshotId").asString();
        JsonNode mixedBefore =
                f.client().get("/portfolios/" + f.portfolioId() + "/snapshots/" + mixedSnapshot).data();
        assertThat(f.client().send("PATCH", "/allocations/" + yAllocation.path("allocationId").asString(),
                                Map.of("portfolioId", other),
                                Map.of("If-Match", "\"v" + yAllocation.path("version").asInt() + "\"",
                                        "Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(200);
        worker.drain();
        String otherSnapshot =
                detail(f.client(), other).path("portfolio").path("valuation").path("snapshotId").asString();
        JsonNode otherBefore = f.client().get("/portfolios/" + other + "/snapshots/" + otherSnapshot).data();
        assertDecimal(otherBefore.path("snapshot").path("totalValueKrw"), "2500000");

        int version = Integer.parseInt(
                f.client().get("/accounts/" + f.account1()).etag().replaceAll("\\D", ""));
        accountService.delete(userId(f.email()), UUID.fromString(f.account1()), version);
        worker.drain();

        // 계좌1이 들어 있던 스냅샷: 금액·비중·이탈만 비고, 평가 시각·계획 버전·상태는 그대로다.
        JsonNode redacted = f.client().get("/portfolios/" + f.portfolioId() + "/snapshots/" + mixedSnapshot).data();
        JsonNode snapshot = redacted.path("snapshot");
        assertThat(snapshot.path("redactionReason").asString()).isEqualTo("ACCOUNT_DELETED");
        assertThat(snapshot.path("redactedAt").isNull()).isFalse();
        assertThat(snapshot.path("totalValueKrw").isNull()).isTrue();
        assertThat(snapshot.path("knownValueKrw").isNull()).isTrue();
        assertThat(snapshot.path("valuationAt")).isEqualTo(mixedBefore.path("snapshot").path("valuationAt"));
        assertThat(snapshot.path("planVersionNumber").asInt()).isEqualTo(1);
        assertThat(snapshot.path("calculationStatus").asString()).isEqualTo("COMPLETE");
        for (JsonNode item : redacted.path("items")) {
            assertThat(item.path("valueKrw").isNull()).isTrue();
            assertThat(item.path("currentWeightPct").isNull()).isTrue();
            assertThat(item.path("driftPp").isNull()).isTrue();
            // 목표는 계획의 값이라 남는다.
            assertThat(item.path("targetWeightPct").isNull()).isFalse();
        }
        // 목록에도 금액 없이 사유가 나온다.
        boolean listed = false;
        for (JsonNode row : f.client().get("/portfolios/" + f.portfolioId() + "/snapshots").data().path("items")) {
            if (row.path("snapshotId").asString().equals(mixedSnapshot)) {
                listed = true;
                assertThat(row.path("totalValueKrw").isNull()).isTrue();
                assertThat(row.path("redactionReason").asString()).isEqualTo("ACCOUNT_DELETED");
            }
        }
        assertThat(listed).isTrue();
        // 그 계좌가 없던 스냅샷은 그대로다.
        assertThat(f.client().get("/portfolios/" + other + "/snapshots/" + otherSnapshot).data())
                .isEqualTo(otherBefore);
        // 삭제된 계좌를 가리키는 입력 참조는 남지 않는다.
        assertThat(jdbc.sql("SELECT COUNT(*) FROM valuation_input_reference WHERE reference_type = 'ACCOUNT' "
                                + "AND reference_id = ?")
                        .param(UuidV7.toBytes(UUID.fromString(f.account1())))
                        .query(Integer.class)
                        .single())
                .isZero();
        // 현재 평가는 남은 자산(계좌2의 현금)으로 계산된다.
        assertDecimal(detail(f.client(), f.portfolioId()).path("portfolio").path("valuation").path("totalValueKrw"),
                "1000000");
    }

    // --- 삭제 (ADR 0033) ---

    private static ApiClient.Response deletePortfolio(ApiClient client, String portfolioId, String etag, String name) {
        return client.send("DELETE", "/portfolios/" + portfolioId, Map.of("confirmName", name), Map.of("If-Match", etag));
    }

    /** AT-117 이름을 다시 적어야 지워지고, 딸린 기록은 모두 사라지며 원장과 다른 포트폴리오는 그대로다. */
    @Test
    void at117_deletingNeedsTheNameAndRemovesEverythingButTheLedger() {
        Fixture f = fixture();
        ApiClient client = f.client();
        String other = createPortfolio(client, "다른 포트폴리오");
        publishPlan(client, f.portfolioId(), fixtureTargets(), "계획", "본문", null);
        publishPlan(client, f.portfolioId(), fixtureTargets(), "계획 2", "본문 2", "목표를 다시 정리함");
        String base = "/portfolios/" + f.portfolioId();
        ApiClient.Response review = client.send("POST", base + "/reviews", Map.of("decision", "KEEP"),
                Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(review.status()).as(review.body().toString()).isEqualTo(201);
        ApiClient.Response correction = client.send("POST", base + "/reviews",
                Map.of("decision", "REVISE", "correctionOfReviewId", review.data().path("reviewId").asString()),
                Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(correction.status()).as(correction.body().toString()).isEqualTo(201);

        ApiClient.Response report = client.send("POST", base + "/reports",
                Map.of("template", "BLANK", "tags", List.of("반도체"), "instrumentIds", List.of(LedgerFixture.X.toString())),
                Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(report.status()).as(report.body().toString()).isEqualTo(201);
        String reportId = report.data().path("report").path("reportId").asString();
        ApiClient.Response saved = client.send("PUT", "/reports/" + reportId + "/draft",
                Map.of("reportTitle", "공개 분석", "bodyMarkdown", "## 근거"),
                Map.of("If-Match", client.get("/reports/" + reportId + "/draft").etag()));
        assertThat(client.send("POST", "/reports/" + reportId + "/revisions", null,
                                Map.of("If-Match", saved.etag(), "Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(201);
        assertThat(client.send("PATCH", "/reports/" + reportId, Map.of("visibility", "PUBLIC"),
                                Map.of("If-Match", client.get("/reports/" + reportId).etag()))
                        .status())
                .isEqualTo(200);
        ApiClient reader = loggedIn(verifiedUser());
        assertThat(reader.get("/shared-reports/" + reportId).status()).isEqualTo(200);

        String etag = client.get(base).etag();
        JsonNode slotsBefore = client.get("/asset-slots").data();
        JsonNode entriesBefore = client.get("/transactions").data();
        List<String> bodies = jdbc.sql("""
                        SELECT body_object_key FROM portfolio_plan_version WHERE portfolio_id = :id
                        UNION ALL SELECT v.body_object_key FROM portfolio_report_revision v
                        JOIN portfolio_report r ON r.id = v.report_id WHERE r.portfolio_id = :id
                        """)
                .param("id", UuidV7.toBytes(UUID.fromString(f.portfolioId())))
                .query(String.class).list();
        assertThat(bodies).hasSize(3);

        // 지워지지 않는 경우: 남, 다른 이름, 이름 없음, 옛 버전.
        assertThat(deletePortfolio(reader, f.portfolioId(), etag, "장기 성장").status()).isEqualTo(404);
        ApiClient.Response wrong = deletePortfolio(client, f.portfolioId(), etag, "장기성장");
        assertThat(wrong.status()).isEqualTo(400);
        assertThat(wrong.body().path("error").path("details").has("confirmName")).isTrue();
        assertThat(client.send("DELETE", base, Map.of(), Map.of("If-Match", etag)).status()).isEqualTo(400);
        assertThat(deletePortfolio(client, f.portfolioId(), "\"v99\"", "장기 성장").errorCode())
                .isEqualTo("VERSION_CONFLICT");
        assertThat(client.get(base + "/plans").data().path("items")).hasSize(2);

        assertThat(deletePortfolio(client, f.portfolioId(), etag, " 장기 성장 ").status()).isEqualTo(204);

        for (String path : List.of("", "/plans", "/allocations", "/reviews", "/snapshots", "/reports")) {
            assertThat(client.get(base + path).status()).as(path).isEqualTo(404);
        }
        assertThat(client.get("/reports/" + reportId).status()).isEqualTo(404);
        assertThat(reader.get("/shared-reports/" + reportId).status()).isEqualTo(404);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM portfolio WHERE id = ?")
                        .param(UuidV7.toBytes(UUID.fromString(f.portfolioId()))).query(Integer.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT DISTINCT status FROM report_object WHERE object_key IN (:keys)")
                        .param("keys", bodies).query(String.class).list())
                .containsExactly("DELETE_PENDING");
        assertThat(client.get("/asset-slots").data()).isEqualTo(slotsBefore);
        assertThat(client.get("/transactions").data()).isEqualTo(entriesBefore);
        assertThat(client.get("/portfolios").data().path("items")).hasSize(1);

        // 담겼던 자산은 미배정이 되어 다른 포트폴리오에 담을 수 있고, 뒤늦은 재계산은 건너뛴다.
        allocateOk(client, other, List.of(f.slotByKey().get(key(LedgerFixture.X))));
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(
                status -> recalculations.forPortfolio(UUID.fromString(f.portfolioId()), null));
        worker.drain();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM job_task WHERE status = 'FAILED' AND target_id = ?")
                        .param(f.portfolioId()).query(Integer.class).single())
                .isZero();
    }

    /** AT-117 보관한 포트폴리오도 지울 수 있다. */
    @Test
    void at117_archivedPortfoliosCanBeDeleted() {
        ApiClient client = loggedIn(verifiedUser());
        String portfolioId = createPortfolio(client, "보관할 것");
        ApiClient.Response archived = client.send("PATCH", "/portfolios/" + portfolioId, Map.of("status", "ARCHIVED"),
                Map.of("If-Match", client.get("/portfolios/" + portfolioId).etag(),
                        "Idempotency-Key", LedgerFixture.key()));
        assertThat(archived.status()).isEqualTo(200);
        assertThat(deletePortfolio(client, portfolioId, archived.etag(), "보관할 것").status()).isEqualTo(204);
        assertThat(client.get("/portfolios").data().path("items")).isEmpty();
    }

    // --- 점검 기록 ---

    @Test
    void reviewsAreAppendOnlyAndCorrectionsLinkToTheOriginal() {
        Fixture f = fixture();
        String base = "/portfolios/" + f.portfolioId() + "/reviews";
        // 발행된 계획이 있어야 한다.
        assertThat(f.client().send("POST", base, Map.of("decision", "KEEP"),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(400);
        publishPlan(f.client(), f.portfolioId(), fixtureTargets(), "계획", "본문", null);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decision", "ABANDON");
        body.put("supportingEvidenceMarkdown", "가설이 맞았던 근거");
        body.put("opposingEvidenceMarkdown", "<script>alert(1)</script> 틀렸던 근거");
        body.put("nextCheckAt", "2027-03-31T00:00:00Z");
        String idempotencyKey = LedgerFixture.key();
        ApiClient.Response created = f.client().send("POST", base, body, Map.of("Idempotency-Key", idempotencyKey));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        String reviewId = created.data().path("reviewId").asString();
        assertThat(created.data().path("planVersionNumber").asInt()).isEqualTo(1);
        assertThat(created.data().path("decision").asString()).isEqualTo("ABANDON");
        // 같은 키로 다시 보내면 기록이 늘지 않는다.
        assertThat(f.client().send("POST", base, body, Map.of("Idempotency-Key", idempotencyKey)).data()
                        .path("reviewId").asString())
                .isEqualTo(reviewId);

        // ABANDON이어도 보관·매도는 일어나지 않는다.
        JsonNode detail = detail(f.client(), f.portfolioId());
        assertThat(detail.path("portfolio").path("status").asString()).isEqualTo("ACTIVE");
        assertThat(detail.path("holdings")).hasSize(4);

        // 정정은 이전 기록을 가리키는 새 기록이다.
        Map<String, Object> correction = new LinkedHashMap<>(body);
        correction.put("decision", "REVISE");
        correction.put("correctionOfReviewId", reviewId);
        ApiClient.Response corrected =
                f.client().send("POST", base, correction, Map.of("Idempotency-Key", LedgerFixture.key()));
        assertThat(corrected.status()).isEqualTo(201);
        assertThat(corrected.data().path("correctionOfReviewId").asString()).isEqualTo(reviewId);
        JsonNode list = f.client().get(base).data().path("items");
        assertThat(list).hasSize(2);

        // 고치거나 지우는 길은 없다.
        assertThat(f.client().send("PATCH", base + "/" + reviewId, Map.of("decision", "KEEP"), Map.of()).status())
                .isIn(404, 405);
        assertThat(f.client().send("DELETE", base + "/" + reviewId, null, Map.of()).status()).isIn(404, 405);
        // 잘못된 값.
        assertThat(f.client().send("POST", base, Map.of("decision", "SELL"),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(400);
        assertThat(f.client().send("POST", base, Map.of("decision", "KEEP", "correctionOfReviewId",
                                        UUID.randomUUID().toString()),
                                Map.of("Idempotency-Key", LedgerFixture.key()))
                        .status())
                .isEqualTo(400);
    }
}
