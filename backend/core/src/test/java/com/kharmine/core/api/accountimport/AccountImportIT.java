package com.kharmine.core.api.accountimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.accountimport.AccountImportService;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Balance;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Broker;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Cash;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Credentials;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Holding;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Unsupported;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.FakeBrokerAccountReader;
import com.kharmine.core.support.LedgerFixture;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** 계좌 불러오기 인수 테스트 AT-82~84 (SPEC 6.1, ADR 0020). */
@ExtendWith(OutputCaptureExtension.class)
class AccountImportIT extends ApiIntegrationTest {

    private static final String KEY = "USERKEY" + UUID.randomUUID().toString().replace("-", "");
    private static final String SECRET = "USERSECRET" + UUID.randomUUID().toString().replace("-", "");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    FakeBrokerAccountReader broker;

    @BeforeEach
    void setUp() {
        LedgerFixture.ensureInstruments(jdbc);
        broker.failure = null;
        broker.balance = new Balance(
                List.of(holding("XKRX", "KHX", "KRW", "90", "50000", null),
                        holding("XNAS", "KHUS", "USD", "1.5", "100.123456789012", null),
                        holding("XKRX", "KHY", "KRW", "0.5", "1", null),
                        holding("XKRX", "NOPE01", "KRW", "1", null, null),
                        holding("XKRX", "KHZ", "KRW", "1", "1", Unsupported.CREDIT),
                        // 증권사가 시장을 알려 주지 않은 종목: 코드와 통화가 같은 종목이 하나뿐이면 맞춘다.
                        holding("", "KHUS", "USD", "2", null, null)),
                List.of(new Cash("KRW", new BigDecimal("1000000")), new Cash("USD", new BigDecimal("-3"))), true);
    }

    private static Holding holding(
            String market, String symbol, String currency, String quantity, String cost, Unsupported unsupported) {
        return new Holding(market, symbol, "이름 " + symbol, currency, new BigDecimal(quantity),
                cost == null ? null : new BigDecimal(cost), unsupported);
    }

    private static Map<String, Object> keys() {
        return Map.of("broker", "LS_SEC", "appKey", KEY, "appSecret", SECRET);
    }

    private static Map<String, Object> saveBody(String name) {
        return Map.of("broker", "LS_SEC", "name", name,
                "holdings", List.of(
                        Map.of("instrumentId", LedgerFixture.X.toString(), "quantity", "90", "averageCost", "50000"),
                        Map.of("instrumentId", LedgerFixture.US.toString(), "quantity", "1.5")),
                "cash", List.of(Map.of("currency", "KRW", "amount", "1000000")));
    }

    private static ApiClient.Response save(ApiClient client, Map<String, Object> body, String key) {
        return client.send("POST", "/account-imports", body, Map.of("Idempotency-Key", key));
    }

    private static int count(ApiClient client, String path) {
        return client.get(path).data().path("items").size();
    }

    @Test
    @DisplayName("AT-82 불러오기만 하면 아무것도 저장되지 않고, 키는 DB·로그·응답 어디에도 없다")
    void at82_previewStoresNothing(CapturedOutput output) {
        ApiClient alice = loggedIn(verifiedUser());
        ApiClient.Response preview = alice.post("/account-imports/preview", keys());

        assertThat(preview.status()).as(preview.body().toString()).isEqualTo(200);
        assertThat(preview.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        JsonNode holdings = preview.data().path("holdings");
        assertThat(holdings.get(0).path("instrumentId").asString()).isEqualTo(LedgerFixture.X.toString());
        assertThat(holdings.get(1).path("averageCost").asString()).startsWith("100.123456789");
        assertThat(holdings.get(2).path("unsupportedReason").asString()).isEqualTo("FRACTIONAL_QUANTITY");
        assertThat(holdings.get(3).path("unsupportedReason").asString()).isEqualTo("UNKNOWN_INSTRUMENT");
        assertThat(holdings.get(3).path("instrumentId").isNull()).isTrue();
        assertThat(holdings.get(4).path("unsupportedReason").asString()).isEqualTo("CREDIT");
        assertThat(holdings.get(5).path("instrumentId").asString()).isEqualTo(LedgerFixture.US.toString());
        assertThat(count(alice, "/accounts")).isZero();
        assertThat(count(alice, "/portfolios")).isZero();

        broker.failure = new MarketDataException(Kind.AUTH_FAILED, 0);
        ApiClient.Response refused = alice.post("/account-imports/preview", keys());
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.errorCode()).isEqualTo("BROKER_CREDENTIALS_REJECTED");
        broker.failure = new MarketDataException(Kind.TIMEOUT, 0);
        ApiClient.Response down = alice.post("/account-imports/preview", keys());
        assertThat(down.status()).isEqualTo(503);
        ApiClient.Response broken = alice.post(
                "/account-imports/preview", Map.of("broker", "LS_SEC", "appKey", KEY, "appSecret", SECRET + " x"));
        assertThat(broken.status()).isEqualTo(400);

        for (ApiClient.Response response : List.of(preview, refused, down, broken)) {
            assertThat(response.body().toString()).doesNotContain(KEY).doesNotContain(SECRET);
        }
        assertThat(output.getAll()).doesNotContain(KEY).doesNotContain(SECRET);
        assertThat(columnsContaining(KEY)).isEmpty();
        assertThat(columnsContaining(SECRET)).isEmpty();
    }

    /** 문자열을 담을 수 있는 모든 컬럼에서 값을 찾는다. */
    private List<String> columnsContaining(String value) {
        return jdbc.sql("""
                        SELECT table_name, column_name FROM information_schema.columns
                        WHERE table_schema = DATABASE()
                          AND data_type IN ('varchar', 'char', 'text', 'mediumtext', 'longtext', 'json', 'blob', 'longblob')
                        """)
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)})
                .list().stream()
                .filter(column -> jdbc.sql("SELECT COUNT(*) FROM `" + column[0] + "` WHERE INSTR(CAST(`" + column[1]
                                + "` AS CHAR), ?) > 0")
                        .param(value).query(Integer.class).single() > 0)
                .map(column -> column[0] + "." + column[1])
                .toList();
    }

    @Test
    @DisplayName("AT-83 저장하면 계좌 하나와 그 계좌 전체가 배정된 포트폴리오 하나가 생긴다. 같은 멱등키는 한 번만")
    void at83_saveCreatesOneAccountAndOnePortfolio() {
        ApiClient alice = loggedIn(verifiedUser());
        String key = "import-" + UUID.randomUUID();
        ApiClient.Response saved = save(alice, saveBody("내 LS 계좌"), key);
        assertThat(saved.status()).as(saved.body().toString()).isEqualTo(201);
        String portfolio = saved.data().path("portfolioId").asString();
        assertThat(save(alice, saveBody("내 LS 계좌"), key).data().path("portfolioId").asString()).isEqualTo(portfolio);

        JsonNode accounts = alice.get("/accounts").data().path("items");
        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).path("name").asString()).isEqualTo("내 LS 계좌");
        assertThat(accounts.get(0).path("institutionLabel").asString()).isEqualTo("LS증권");
        assertThat(count(alice, "/portfolios")).isEqualTo(1);
        // 종목 2개와 원화 현금이 모두 배정되고, 배정되지 않은 자산은 없다.
        assertThat(count(alice, "/portfolios/" + portfolio + "/allocations?active=true")).isEqualTo(3);
        assertThat(count(alice, "/assets?allocationStatus=UNALLOCATED")).isZero();
        assertThat(count(alice, "/transactions")).isEqualTo(3);

        ApiClient bob = loggedIn(verifiedUser());
        assertThat(bob.get("/portfolios/" + portfolio).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("AT-96 실물 자산과 가상 자산은 한 포트폴리오에 섞이지 않는다")
    void at96_realAndVirtualAssetsNeverShareAPortfolio() throws Exception {
        ApiClient alice = loggedIn(verifiedUser());
        String real = save(alice, saveBody("실물"), "import-" + UUID.randomUUID()).data().path("portfolioId").asString();
        String realAccount = alice.get("/accounts").data().path("items").get(0).path("id").asString();
        String mockAccount = LedgerFixture.createAccount(alice, "가상");
        LedgerFixture.recordOk(alice, LedgerFixture.cashIn(mockAccount, "1000000"));
        String mockCash = alice.get("/accounts/" + mockAccount).data().path("holdings").get(0).path("assetSlotId").asString();
        String mock = portfolio(alice, "가상");
        assertThat(kind(alice, mock)).isEqualTo("null"); // 비어 있으면 아직 정해지지 않았다.
        assertThat(kind(alice, real)).isEqualTo("REAL");
        for (JsonNode account : alice.get("/accounts").data().path("items")) {
            assertThat(account.path("kind").asString())
                    .isEqualTo(account.path("id").asString().equals(realAccount) ? "REAL" : "VIRTUAL");
        }

        for (JsonNode asset : alice.get("/assets").data().path("items")) {
            assertThat(asset.path("accountKind").asString())
                    .isEqualTo(asset.path("accountId").asString().equals(realAccount) ? "REAL" : "VIRTUAL");
        }

        // 배정
        assertMismatch(allocate(alice, real, mockCash));
        assertThat(allocate(alice, mock, mockCash).status()).isEqualTo(201);
        assertThat(kind(alice, mock)).isEqualTo("VIRTUAL");

        // 이동
        JsonNode realAllocation = alice.get("/portfolios/" + real + "/allocations?active=true").data().path("items").get(0);
        String realSlot = realAllocation.path("assetSlotId").asString();
        assertMismatch(alice.send("PATCH", "/allocations/" + realAllocation.path("allocationId").asString(),
                Map.of("portfolioId", mock),
                Map.of("If-Match", "\"v" + realAllocation.path("version").asInt() + "\"", "Idempotency-Key", LedgerFixture.key())));

        // 매수. 거절되면 거래도 남지 않는다.
        int transactions = count(alice, "/transactions");
        for (String[] pair : new String[][] {{realAccount, mock}, {mockAccount, real}}) {
            Map<String, Object> buy = new java.util.LinkedHashMap<>(LedgerFixture.buy(pair[0], LedgerFixture.Y, "1", "10"));
            buy.put("affectsCash", false);
            buy.put("portfolioId", pair[1]);
            assertMismatch(alice.send("POST", "/transactions", buy, Map.of("Idempotency-Key", LedgerFixture.key())));
        }
        assertThat(count(alice, "/transactions")).isEqualTo(transactions);

        // 빈 포트폴리오에 두 가지를 한 번에 넣어도, 동시에 넣어도 한쪽만 담긴다.
        String empty = portfolio(alice, "빈 것");
        assertThat(alice.send("DELETE", "/allocations/" + realAllocation.path("allocationId").asString(), null,
                Map.of("If-Match", "\"v" + realAllocation.path("version").asInt() + "\"", "Idempotency-Key", LedgerFixture.key()))
                .status()).isLessThan(300);
        JsonNode mockAllocation = alice.get("/portfolios/" + mock + "/allocations?active=true").data().path("items").get(0);
        assertThat(alice.send("DELETE", "/allocations/" + mockAllocation.path("allocationId").asString(), null,
                Map.of("If-Match", "\"v" + mockAllocation.path("version").asInt() + "\"", "Idempotency-Key", LedgerFixture.key()))
                .status()).isLessThan(300);
        assertMismatch(allocate(alice, empty, realSlot, mockCash));
        assertThat(kind(alice, empty)).isEqualTo("null");
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> allocate(alice, empty, realSlot).status());
            var second = pool.submit(() -> allocate(alice, empty, mockCash).status());
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(201, 409);
        }

        // 보관해도 구분은 남는다.
        String before = kind(alice, real);
        ApiClient.Response detail = alice.get("/portfolios/" + real);
        assertThat(alice.send("PATCH", "/portfolios/" + real, Map.of("status", "ARCHIVED"),
                Map.of("If-Match", "\"v" + detail.data().path("portfolio").path("version").asInt() + "\"", "Idempotency-Key", LedgerFixture.key()))
                .status()).isEqualTo(200);
        assertThat(kind(alice, real)).isEqualTo(before);

        // 모자란 만큼은 가상 계좌에서 사고 나머지는 실물 계좌에서 담는 것도 섞는 것이다.
        String another = portfolio(alice, "또 빈 것");
        Map<String, Object> buy = new java.util.LinkedHashMap<>(LedgerFixture.buy(mockAccount, LedgerFixture.X, "10", "100"));
        buy.put("affectsCash", false);
        buy.put("portfolioId", another);
        buy.put("portfolioQuantity", "30");
        buy.put("portfolioRestAccountId", realAccount);
        assertMismatch(alice.send("POST", "/transactions", buy, Map.of("Idempotency-Key", LedgerFixture.key())));
        assertThat(count(alice, "/transactions")).isEqualTo(transactions);
        assertThat(kind(alice, another)).isEqualTo("null");

        // V0084는 전에 불러온 계좌를 거래 메모로 알아본다.
        jdbc.sql("UPDATE asset_account SET kind = 'VIRTUAL' WHERE id = UUID_TO_BIN(?)").param(realAccount).update();
        String script = new org.springframework.core.io.ClassPathResource("db/migration/V0084__account_kind.sql")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        jdbc.sql(script.substring(script.indexOf("UPDATE asset_account")).replace(";", "")).update();
        assertThat(alice.get("/accounts/" + realAccount).data().path("account").path("kind").asString()).isEqualTo("REAL");
        assertThat(alice.get("/accounts/" + mockAccount).data().path("account").path("kind").asString()).isEqualTo("VIRTUAL");
    }

    private static String portfolio(ApiClient client, String name) {
        return client.send("POST", "/portfolios", Map.of("name", name), Map.of("Idempotency-Key", LedgerFixture.key()))
                .data().path("portfolioId").asString();
    }

    private static String kind(ApiClient client, String portfolioId) {
        JsonNode kind = client.get("/portfolios/" + portfolioId).data().path("portfolio").path("kind");
        return kind.isNull() ? "null" : kind.asString();
    }

    private static ApiClient.Response allocate(ApiClient client, String portfolioId, String... slots) {
        return client.send("POST", "/portfolios/" + portfolioId + "/allocations", Map.of("assetSlotIds", List.of(slots)),
                Map.of("Idempotency-Key", LedgerFixture.key()));
    }

    private static void assertMismatch(ApiClient.Response response) {
        assertThat(response.status()).as(response.body().toString()).isEqualTo(409);
        assertThat(response.errorCode()).isEqualTo("ACCOUNT_KIND_MISMATCH");
    }

    @Test
    @DisplayName("AT-83 하나라도 저장할 수 없으면 계좌도 포트폴리오도 남지 않는다")
    void at83_saveIsAllOrNothing() {
        ApiClient alice = loggedIn(verifiedUser());
        List<Map<String, Object>> bad = List.of(
                Map.of("broker", "LS_SEC", "name", "계좌", "holdings", List.of(), "cash", List.of()),
                Map.of("broker", "LS_SEC", "name", "계좌", "holdings", List.of(
                        Map.of("instrumentId", LedgerFixture.X.toString(), "quantity", "1"),
                        Map.of("instrumentId", LedgerFixture.X.toString(), "quantity", "1"))),
                Map.of("broker", "LS_SEC", "name", "계좌", "holdings", List.of(
                        Map.of("instrumentId", LedgerFixture.X.toString(), "quantity", "1"),
                        Map.of("instrumentId", UUID.randomUUID().toString(), "quantity", "1"))),
                Map.of("broker", "LS_SEC", "name", "계좌", "holdings", List.of(
                        Map.of("instrumentId", LedgerFixture.X.toString(), "quantity", "1.5"))),
                Map.of("broker", "LS_SEC", "name", "계좌", "cash", List.of(Map.of("currency", "KRW", "amount", "-1"))));
        for (Map<String, Object> body : bad) {
            assertThat(save(alice, body, "bad-" + UUID.randomUUID()).status()).as(body.toString()).isEqualTo(400);
        }
        assertThat(count(alice, "/accounts")).isZero();
        assertThat(count(alice, "/portfolios")).isZero();
    }

    @Test
    @DisplayName("AT-84 로그인·횟수 제한·꺼진 환경")
    void at84_limits() {
        assertThat(browser().post("/account-imports/preview", keys()).status()).isEqualTo(401);
        ApiClient alice = loggedIn(verifiedUser());
        for (int i = 0; i < 5; i++) {
            assertThat(alice.post("/account-imports/preview", keys()).status()).isEqualTo(200);
        }
        int before = broker.calls.get();
        ApiClient.Response limited = alice.post("/account-imports/preview", keys());
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        assertThat(broker.calls.get()).isEqualTo(before);

        AccountImportService off = new AccountImportService(Map.of(), null, null, null, null, Clock.systemUTC());
        assertThatThrownBy(() -> off.preview(UUID.randomUUID(), Broker.LS_SEC, new Credentials(KEY, SECRET)))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.PROVIDER_NOT_IMPLEMENTED));
        // 켜져 있는지는 /me가 알려 준다. 꺼져 있으면 화면이 버튼을 그리지 않아 증권사 키가 서버로 오지 않는다.
        assertThat(off.enabled()).isFalse();
        assertThat(alice.get("/me").data().path("accountImportEnabled").asBoolean()).isTrue();
    }
}
