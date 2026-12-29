package com.kharmine.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.identity.AccountMailer;
import com.kharmine.common.application.identity.RegistrationService;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.ProviderRateLimiter;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter;
import com.kharmine.common.testsupport.KharmineMySql;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MCP 서버를 실제 HTTP·MySQL로 확인한다 (AT-104~AT-109). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpServerIT {

    private static final String MODERN = "2026-07-28";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static final class MovableClock extends Clock {

        final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    static final class Mailbox implements AccountMailer {

        final Map<String, String> tokens = new ConcurrentHashMap<>();

        @Override
        public void sendEmailVerification(String email, String token) {
            tokens.put(email, token);
        }

        @Override
        public void sendPasswordReset(String email, String token) {
            tokens.put(email, token);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Support {

        @Bean
        @Primary
        MovableClock testClock() {
            return new MovableClock();
        }

        @Bean
        @Primary
        Mailbox testMailbox() {
            return new Mailbox();
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    private record Reply(int status, JsonNode body, HttpResponse<String> raw) {

        JsonNode result() {
            assertThat(status).as(raw.body()).isEqualTo(200);
            return body.path("result");
        }

        int errorCode() {
            return body.path("error").path("code").asInt();
        }
    }

    private record User(UUID id, String key) {
    }

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MovableClock clock;

    @Autowired
    Mailbox mailbox;

    @Autowired
    RegistrationService registration;

    @Autowired
    AiAccessKeyService keys;

    @Autowired
    PlanService plans;

    private UUID stock;
    private UUID foreign;

    @BeforeEach
    void setUp() {
        clock.now.set(Instant.now());
        stock = instrument("XKRX", "KHX", "KRW", false);
        foreign = instrument("XNAS", "KHUS", "USD", true);
    }

    // --- 인증 ---

    @Test
    @DisplayName("AT-104 유효한 AI 연결 키만 받는다. 세션 쿠키·지운 키·만료된 키·정지된 계정은 401, 다른 출처는 403")
    void at104_onlyLiveKeysOfActiveAccountsAreAccepted() {
        User user = user();
        String ping = request(1, "ping", null);
        assertThat(post(ping, bearer(user.key())).status()).isEqualTo(200);

        Reply missing = post(ping, Map.of());
        assertThat(missing.status()).isEqualTo(401);
        assertThat(missing.raw().headers().firstValue("WWW-Authenticate")).contains("Bearer");
        assertThat(post(ping, Map.of("Cookie", "KHARMINE_SESSION=" + UUID.randomUUID())).status()).isEqualTo(401);
        assertThat(post(ping, bearer(user.key() + "x")).status()).isEqualTo(401);
        assertThat(post(ping, with(bearer(user.key()), "Origin", "https://evil.example")).status()).isEqualTo(403);
        assertThat(post(ping, with(bearer(user.key()), "Origin", "http://localhost:8088")).status()).isEqualTo(200);
        assertThat(send("GET", "/mcp", null, bearer(user.key())).status()).isEqualTo(405);
        assertThat(send("GET", "/api/v1/me", null, bearer(user.key())).status()).isIn(403, 404);
        assertThat(post(ping, bearer(user.key())).raw().headers().firstValue("Set-Cookie")).isEmpty();

        jdbc.sql("UPDATE app_user SET account_status = 'SUSPENDED' WHERE id = ?")
                .param(UuidV7.toBytes(user.id())).update();
        assertThat(post(ping, bearer(user.key())).status()).isEqualTo(401);
        jdbc.sql("UPDATE app_user SET account_status = 'ACTIVE' WHERE id = ?")
                .param(UuidV7.toBytes(user.id())).update();
        keys.delete(user.id(), keys.list(user.id()).getFirst().id());
        assertThat(post(ping, bearer(user.key())).status()).isEqualTo(401);

        User second = user();
        clock.now.updateAndGet(now -> now.plus(Duration.ofDays(90)));
        assertThat(post(ping, bearer(second.key())).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("AT-104 사용자마다 1분에 60번까지 받는다")
    void at104_requestsAreLimitedPerUser() {
        User user = user();
        String ping = request(1, "ping", null);
        for (int i = 0; i < 60; i++) {
            assertThat(post(ping, bearer(user.key())).status()).isEqualTo(200);
        }
        assertThat(post(ping, bearer(user.key())).status()).isEqualTo(429);
        assertThat(post(ping, bearer(user().key())).status()).isEqualTo(200);
        clock.now.updateAndGet(now -> now.plusSeconds(60));
        assertThat(post(ping, bearer(user.key())).status()).isEqualTo(200);
    }

    // --- 프로토콜 ---

    @Test
    @DisplayName("AT-105 initialize 방식(2025-11-25, 2025-06-18) 클라이언트가 붙는다")
    void at105_legacyHandshakeWorks() {
        User user = user();
        for (String version : List.of("2025-11-25", "2025-06-18")) {
            JsonNode hello = post(request(1, "initialize", Map.of("protocolVersion", version, "capabilities", Map.of(),
                    "clientInfo", Map.of("name", "t", "version", "1"))), bearer(user.key())).result();
            assertThat(hello.path("protocolVersion").asString()).isEqualTo(version);
            assertThat(hello.path("capabilities").has("tools")).isTrue();
            Map<String, String> headers = with(bearer(user.key()), "MCP-Protocol-Version", version);
            assertThat(post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", headers).status())
                    .isEqualTo(202);
            JsonNode listed = post(request("a", "tools/list", null), headers).result();
            assertThat(listed.has("resultType")).isFalse();
            assertThat(listed.path("tools").size()).isEqualTo(6);
            assertThat(post(request(3, "nope", null), headers).errorCode()).isEqualTo(-32601);
        }
        assertThat(post(request(1, "initialize", Map.of("protocolVersion", "1999-01-01")), bearer(user.key()))
                .result().path("protocolVersion").asString()).isEqualTo("2025-11-25");
        Reply unknown = post(request(1, "tools/list", null),
                with(bearer(user.key()), "MCP-Protocol-Version", "1999-01-01"));
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(unknown.errorCode()).isEqualTo(-32022);
        assertThat(unknown.body().path("error").path("data").path("supported").size()).isEqualTo(3);
    }

    @Test
    @DisplayName("AT-105 2026-07-28 방식: server/discover와 헤더 검사")
    void at105_modernRequestsAreValidated() {
        User user = user();
        JsonNode discovered = modern(user, "server/discover", Map.of(), Map.of()).result();
        assertThat(discovered.path("resultType").asString()).isEqualTo("complete");
        assertThat(discovered.path("supportedVersions").get(0).asString()).isEqualTo(MODERN);
        assertThat(discovered.path("cacheScope").asString()).isEqualTo("private");
        assertThat(modern(user, "tools/list", Map.of(), Map.of()).result().path("tools").size()).isEqualTo(6);
        JsonNode called = modern(user, "tools/call", Map.of("name", "list_portfolios", "arguments", Map.of()),
                Map.of("Mcp-Name", "list_portfolios")).result();
        assertThat(called.path("isError").asBoolean()).isFalse();
        assertThat(called.path("resultType").asString()).isEqualTo("complete");

        assertThat(modern(user, "tools/list", Map.of(), Map.of("Mcp-Method", "tools/call")).errorCode())
                .isEqualTo(-32020);
        assertThat(modern(user, "tools/call", Map.of("name", "list_portfolios"), Map.of()).errorCode())
                .isEqualTo(-32020);
        assertThat(modern(user, "tools/list", Map.of(), Map.of("MCP-Protocol-Version", "2025-11-25")).errorCode())
                .isEqualTo(-32020);
        assertThat(post(request(1, "tools/list", null), with(bearer(user.key()), "MCP-Protocol-Version", MODERN))
                .errorCode()).isEqualTo(-32602);
        Reply unknown = modern(user, "initialize", Map.of(), Map.of());
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(unknown.errorCode()).isEqualTo(-32601);
    }

    @Test
    @DisplayName("AT-105 잘못된 요청은 정해진 JSON-RPC 오류로 답한다")
    void at105_malformedRequestsGetJsonRpcErrors() {
        Map<String, String> auth = bearer(user().key());
        assertThat(post("{", auth).errorCode()).isEqualTo(-32700);
        assertThat(post("", auth).status()).isEqualTo(400);
        assertThat(post("[]", auth).errorCode()).isEqualTo(-32600);
        assertThat(post("{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"ping\"}", auth).errorCode()).isEqualTo(-32600);
        assertThat(post(request(1, "tools/call", Map.of("name", "publish_plan")), auth).errorCode()).isEqualTo(-32602);
        assertThat(post("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\",\"x\":\"" + "a".repeat(600_000) + "\"}", auth)
                .status()).isEqualTo(413);
    }

    // --- 도구 ---

    @Test
    @DisplayName("AT-106 도구는 정해진 여섯 개뿐이고 발행·삭제·공개 도구가 없다. 이 앱에는 저장소·시세 제공자·세션이 없다")
    void at106_noToolCanPublishOrDelete() {
        JsonNode tools = post(request(1, "tools/list", null), bearer(user().key())).result().path("tools");
        assertThat(tools.valueStream().map(tool -> tool.path("name").asString())).containsExactly(
                "search_instruments", "list_portfolios", "get_portfolio_plan", "create_portfolio",
                "create_virtual_account", "save_plan_draft");
        tools.forEach(tool -> {
            assertThat(tool.path("inputSchema").path("type").asString()).isEqualTo("object");
            assertThat(tool.path("annotations").path("destructiveHint").asBoolean(true)).isFalse();
        });
        assertThat(context.getBeanNamesForType(com.kharmine.common.domain.marketdata.MarketDataAdapter.class))
                .isEmpty();
    }

    @Test
    @DisplayName("AT-107 수량을 그대로 적어 가상 계좌와 포트폴리오를 함께 만든다. 같은 요청 키는 한 번만, 실패하면 아무것도 남지 않는다")
    void at107_createsAccountWithHoldingsAtomicallyAndOnce() {
        User user = user();
        Map<String, Object> body = new LinkedHashMap<>(Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "name", "AI 계좌", "portfolioName", "AI 포트폴리오",
                "holdings", List.of(Map.of("instrumentId", stock.toString(), "quantity", "3", "averageCost", "1000")),
                "cash", List.of(Map.of("currency", "KRW", "amount", 500000))));
        JsonNode created = ok(user, "create_virtual_account", body);
        assertThat(created.path("alreadyCreated").asBoolean()).isFalse();
        assertThat(ok(user, "create_virtual_account", body).path("portfolioId"))
                .isEqualTo(created.path("portfolioId"));
        assertThat(count("asset_account WHERE kind = 'VIRTUAL' AND owner_user_id = ?", user)).isEqualTo(1);
        assertThat(count("portfolio WHERE owner_user_id = ?", user)).isEqualTo(1);
        body.put("name", "다른 이름");
        assertThat(failed(user, "create_virtual_account", body)).contains("같은 요청 키");

        body.put("requestKey", "req-" + UUID.randomUUID());
        body.put("cash", List.of(Map.of("currency", "KRW", "amount", "-5")));
        failed(user, "create_virtual_account", body);
        body.put("cash", List.of());
        body.put("holdings", List.of(Map.of("instrumentId", UUID.randomUUID().toString(), "quantity", "1")));
        assertThat(failed(user, "create_virtual_account", body)).contains("search_instruments");
        assertThat(count("asset_account WHERE owner_user_id = ?", user)).isEqualTo(1);
        assertThat(count("portfolio WHERE owner_user_id = ?", user)).isEqualTo(1);
    }

    @Test
    @DisplayName("AT-108 총액과 비중이면 서버가 수량을 계산한다. 가격이 없으면 만들지 않고 갱신만 접수한다")
    void at108_weightsBecomeQuantitiesWithoutRevealingPrices() {
        jdbc.sql("DELETE FROM price_current WHERE instrument_id IN (?, ?)")
                .params(UuidV7.toBytes(stock), UuidV7.toBytes(foreign)).update();
        User user = user();
        Map<String, Object> body = Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "name", "비중 계좌", "portfolioName", "비중 포트폴리오",
                "totalKrw", "100000000",
                "weights", List.of(
                        Map.of("instrumentId", stock.toString(), "weightPct", "50"),
                        Map.of("instrumentId", foreign.toString(), "weightPct", "30"),
                        Map.of("currency", "KRW", "weightPct", "20")));
        assertThat(failed(user, "create_virtual_account", body)).contains("가격을 요청");
        assertThat(count("asset_account WHERE owner_user_id = ?", user)).isZero();

        drainWorker();
        JsonNode created = ok(user, "create_virtual_account", body);
        assertThat(created.path("notice").asString()).contains("모의");
        assertThat(created.propertyNames())
                .containsExactlyInAnyOrder("portfolioId", "draftVersion", "alreadyCreated", "url", "notice");
        assertThat(count("asset_account WHERE owner_user_id = ?", user)).isEqualTo(1);
        assertThat(count("""
                portfolio_allocation a JOIN portfolio p ON p.id = a.portfolio_id
                WHERE a.valid_to IS NULL AND p.owner_user_id = ?""", user)).isEqualTo(3);

        assertThat(failed(user, "create_virtual_account", Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "name", "합계", "totalKrw", "1000000",
                "weights", List.of(Map.of("instrumentId", stock.toString(), "weightPct", "90"))))).contains("100");
        assertThat(failed(user, "create_virtual_account", Map.of(
                "requestKey", "req-" + UUID.randomUUID(), "name", "적은 돈", "totalKrw", "1",
                "weights", List.of(Map.of("instrumentId", stock.toString(), "weightPct", "100"))))).contains("1주도");
    }

    @Test
    @DisplayName("AT-109 계획 초안만 저장한다. 보내지 않은 값은 남고, 버전이 다르면 거부하며, AI가 썼다는 표시가 붙는다")
    void at109_savesDraftOnly() {
        User user = user();
        String portfolio = ok(user, "create_portfolio",
                Map.of("requestKey", "req-" + UUID.randomUUID(), "name", "장기")).path("portfolioId").asString();
        JsonNode saved = ok(user, "save_plan_draft", Map.of(
                "portfolioId", portfolio, "draftVersion", 0, "reportTitle", "장기 계획", "thesisMarkdown", "## 투자 목적\n\n노후",
                "targets", List.of(
                        Map.of("instrumentId", stock.toString(), "targetWeightPct", "70.5", "tolerancePp", "2"),
                        Map.of("currency", "KRW", "targetWeightPct", 29.5))));
        assertThat(saved.path("weightSumIs100").asBoolean()).isTrue();
        assertThat(saved.path("published").asBoolean(true)).isFalse();
        assertThat(saved.path("reviewUrl").asString()).endsWith("/portfolios/" + portfolio + "/plan");
        assertThat(count("portfolio WHERE current_plan_version_id IS NOT NULL AND owner_user_id = ?", user)).isZero();

        assertThat(failed(user, "save_plan_draft",
                Map.of("portfolioId", portfolio, "draftVersion", 0, "reportTitle", "덮어쓰기"))).contains("get_portfolio_plan");
        ok(user, "save_plan_draft", Map.of("portfolioId", portfolio, "draftVersion", 1, "reportSummary", "요약"));
        JsonNode draft = ok(user, "get_portfolio_plan", Map.of("portfolioId", portfolio)).path("draft");
        assertThat(draft.path("reportTitle").asString()).isEqualTo("장기 계획");
        assertThat(draft.path("reportSummary").asString()).isEqualTo("요약");
        assertThat(draft.path("targets").size()).isEqualTo(2);
        assertThat(plans.draft(user.id(), UUID.fromString(portfolio)).draft().aiWritten()).isTrue();
        assertThat(failed(user, "save_plan_draft", Map.of("portfolioId", portfolio, "draftVersion", 2, "titel", "x")))
                .contains("모르는 인자");
    }

    @Test
    @DisplayName("AT-109 남의 포트폴리오는 없는 것과 같고, 권한을 잃은 사용자는 도구를 쓸 수 없다")
    void at109_ownershipAndPermissionsAreChecked() {
        User owner = user();
        User other = user();
        String portfolio = ok(owner, "create_portfolio",
                Map.of("requestKey", "req-" + UUID.randomUUID(), "name", "내 것")).path("portfolioId").asString();
        String hidden = failed(other, "get_portfolio_plan", Map.of("portfolioId", portfolio));
        assertThat(hidden).isEqualTo(
                failed(other, "get_portfolio_plan", Map.of("portfolioId", UUID.randomUUID().toString())));
        assertThat(failed(other, "save_plan_draft",
                Map.of("portfolioId", portfolio, "draftVersion", 0, "reportTitle", "x"))).isEqualTo(hidden);
        assertThat(ok(other, "list_portfolios", Map.of()).path("portfolios").size()).isZero();

        jdbc.sql("DELETE FROM user_group_member WHERE user_id = ?").param(UuidV7.toBytes(owner.id())).update();
        assertThat(failed(owner, "list_portfolios", Map.of())).contains("권한");
    }

    @Test
    @DisplayName("AT-109 종목을 이름과 코드로 찾는다. 가격은 나오지 않는다")
    void at109_searchReturnsNoPrices() {
        JsonNode found = ok(user(), "search_instruments", Map.of("query", "KHX", "market", "XKRX")).path("instruments");
        assertThat(found.get(0).path("instrumentId").asString()).isEqualTo(stock.toString());
        assertThat(found.get(0).propertyNames()).containsExactlyInAnyOrder(
                "instrumentId", "symbol", "name", "market", "currency", "assetType", "fractionalAllowed");
    }

    // --- 도우미 ---

    private JsonNode ok(User user, String tool, Map<String, ?> arguments) {
        JsonNode result = call(user, tool, arguments);
        assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
        // 구조화된 값과 같은 내용을 글로도 준다.
        assertThat(JSON.readTree(result.path("content").get(0).path("text").asString()))
                .isEqualTo(result.path("structuredContent"));
        return result.path("structuredContent");
    }

    private String failed(User user, String tool, Map<String, ?> arguments) {
        JsonNode result = call(user, tool, arguments);
        assertThat(result.path("isError").asBoolean()).as(result.toString()).isTrue();
        return result.path("content").get(0).path("text").asString();
    }

    private JsonNode call(User user, String tool, Map<String, ?> arguments) {
        return post(request(7, "tools/call", Map.of("name", tool, "arguments", arguments)), bearer(user.key())).result();
    }

    private Reply modern(User user, String method, Map<String, ?> params, Map<String, String> overrides) {
        Map<String, Object> all = new LinkedHashMap<>(params);
        all.put("_meta", Map.of("io.modelcontextprotocol/protocolVersion", MODERN,
                "io.modelcontextprotocol/clientCapabilities", Map.of()));
        Map<String, String> headers = new LinkedHashMap<>(bearer(user.key()));
        headers.put("MCP-Protocol-Version", MODERN);
        headers.put("Mcp-Method", method);
        headers.putAll(overrides);
        return post(request(1, method, all), headers);
    }

    private static String request(Object id, String method, Map<String, ?> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("method", method);
        if (params != null) {
            body.put("params", params);
        }
        return JSON.writeValueAsString(body);
    }

    private static Map<String, String> bearer(String key) {
        return Map.of("Authorization", "Bearer " + key);
    }

    private static Map<String, String> with(Map<String, String> headers, String name, String value) {
        Map<String, String> all = new LinkedHashMap<>(headers);
        all.put(name, value);
        return all;
    }

    private Reply post(String body, Map<String, String> headers) {
        return send("POST", "/mcp", body, headers);
    }

    private Reply send(String method, String path, String body, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null
                        ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::header);
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            boolean json = response.headers().firstValue("Content-Type").orElse("").startsWith("application/json");
            return new Reply(response.statusCode(),
                    json ? JSON.readTree(response.body()) : JSON.createObjectNode(), response);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private User user() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        String email = "mcp-" + suffix + "@example.com";
        registration.register(email, "correct horse battery staple", "m" + suffix);
        registration.verifyEmail(mailbox.tokens.get(email));
        UUID id = UuidV7.fromBytes(jdbc.sql("SELECT id FROM app_user WHERE email_normalized = ?")
                .param(email).query(byte[].class).single());
        return new User(id, keys.create(id, "테스트").key());
    }

    private int count(String fromWhere, User user) {
        return jdbc.sql("SELECT COUNT(*) FROM " + fromWhere).param(UuidV7.toBytes(user.id()))
                .query(Integer.class).single();
    }

    private UUID instrument(String mic, String symbol, String currency, boolean fractional) {
        jdbc.sql("""
                        INSERT IGNORE INTO instrument (id, created_at, updated_at, venue_mic, symbol, currency,
                            asset_type, name, fractional_allowed, valid_from)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), ?, ?, ?, 'STOCK', ?, ?, '2020-01-01')
                        """)
                .params(UuidV7.toBytes(UUID.randomUUID()), mic, symbol, currency, "가상종목 " + symbol, fractional)
                .update();
        UUID id = UuidV7.fromBytes(jdbc.sql("SELECT id FROM instrument WHERE active_listing_key = ?")
                .param(mic + ":" + symbol).query(byte[].class).single());
        jdbc.sql("""
                        INSERT IGNORE INTO provider_instrument_map (provider_id, provider_instrument_id, instrument_id,
                            valid_from, valid_to)
                        SELECT p.id, ?, ?, '2020-01-01', NULL FROM market_data_provider p WHERE p.code = 'MOCK'
                          AND NOT EXISTS (SELECT 1 FROM provider_instrument_map m
                                          WHERE m.provider_id = p.id AND m.instrument_id = ?)
                        """)
                .params("MOCK:" + mic + ":" + symbol, UuidV7.toBytes(id), UuidV7.toBytes(id))
                .update();
        return id;
    }

    /** worker 프로세스가 하는 일을 대신한다. 이 앱의 빈이 아니라 테스트가 직접 만든다. */
    private void drainWorker() {
        PriceFetcher fetcher = new PriceFetcher(
                new MockMarketDataAdapter(), context.getBean(MarketDataStore.class), new ProviderRateLimiter(clock, 10),
                context.getBean(Ids.class), clock, duration -> clock.now.updateAndGet(now -> now.plus(duration)));
        LightweightTaskRunner runner = new LightweightTaskRunner(
                context.getBean(JobQueue.class), fetcher, context.getBean(PortfolioEvaluator.class),
                context.getBean(RecalculationRequests.class), context.getBean(BadgeService.class), clock, "mcp-test");
        while (runner.runNext()) {
            // 큐가 빌 때까지
        }
    }
}
