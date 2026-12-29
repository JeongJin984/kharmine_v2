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

/** MCP 서버를 실제 HTTP·MySQL로 띄우고 AI 앱처럼 부르는 시험의 공통 부분. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class McpTestSupport {

    static final String MODERN = "2026-07-28";
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final HttpClient HTTP = HttpClient.newHttpClient();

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

    record Reply(int status, JsonNode body, HttpResponse<String> raw) {

        JsonNode result() {
            assertThat(status).as(raw.body()).isEqualTo(200);
            return body.path("result");
        }

        int errorCode() {
            return body.path("error").path("code").asInt();
        }
    }

    record User(UUID id, String key) {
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

    UUID stock;
    UUID foreign;

    @BeforeEach
    void setUp() {
        clock.now.set(Instant.now());
        stock = instrument("XKRX", "KHX", "KRW", false);
        foreign = instrument("XNAS", "KHUS", "USD", true);
    }

    // --- 도우미 ---

    JsonNode ok(User user, String tool, Map<String, ?> arguments) {
        JsonNode result = call(user, tool, arguments);
        assertThat(result.path("isError").asBoolean()).as(result.toString()).isFalse();
        // 구조화된 값과 같은 내용을 글로도 준다.
        assertThat(JSON.readTree(result.path("content").get(0).path("text").asString()))
                .isEqualTo(result.path("structuredContent"));
        return result.path("structuredContent");
    }

    String failed(User user, String tool, Map<String, ?> arguments) {
        JsonNode result = call(user, tool, arguments);
        assertThat(result.path("isError").asBoolean()).as(result.toString()).isTrue();
        return result.path("content").get(0).path("text").asString();
    }

    JsonNode call(User user, String tool, Map<String, ?> arguments) {
        return post(request(7, "tools/call", Map.of("name", tool, "arguments", arguments)), bearer(user.key())).result();
    }

    Reply modern(User user, String method, Map<String, ?> params, Map<String, String> overrides) {
        Map<String, Object> all = new LinkedHashMap<>(params);
        all.put("_meta", Map.of("io.modelcontextprotocol/protocolVersion", MODERN,
                "io.modelcontextprotocol/clientCapabilities", Map.of()));
        Map<String, String> headers = new LinkedHashMap<>(bearer(user.key()));
        headers.put("MCP-Protocol-Version", MODERN);
        headers.put("Mcp-Method", method);
        headers.putAll(overrides);
        return post(request(1, method, all), headers);
    }

    static String request(Object id, String method, Map<String, ?> params) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", id);
        body.put("method", method);
        if (params != null) {
            body.put("params", params);
        }
        return JSON.writeValueAsString(body);
    }

    static Map<String, String> bearer(String key) {
        return Map.of("Authorization", "Bearer " + key);
    }

    static Map<String, String> with(Map<String, String> headers, String name, String value) {
        Map<String, String> all = new LinkedHashMap<>(headers);
        all.put(name, value);
        return all;
    }

    Reply post(String body, Map<String, String> headers) {
        return send("POST", "/mcp", body, headers);
    }

    Reply send(String method, String path, String body, Map<String, String> headers) {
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

    User user() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        String email = "mcp-" + suffix + "@example.com";
        registration.register(email, "correct horse battery staple", "m" + suffix);
        registration.verifyEmail(mailbox.tokens.get(email));
        UUID id = UuidV7.fromBytes(jdbc.sql("SELECT id FROM app_user WHERE email_normalized = ?")
                .param(email).query(byte[].class).single());
        return new User(id, keys.create(id, "테스트").key());
    }

    int count(String fromWhere, User user) {
        return jdbc.sql("SELECT COUNT(*) FROM " + fromWhere).param(UuidV7.toBytes(user.id()))
                .query(Integer.class).single();
    }

    UUID instrument(String mic, String symbol, String currency, boolean fractional) {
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
    void drainWorker() {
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
