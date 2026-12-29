package com.kharmine.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.integrations.metrics.MetricsServer;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * AT-59 로그·응답 누출 스캔 (시세 키 포함). 눈에 띄는 값으로 실제 요청을 보내고, 로그·응답·지표에 그 값이 있는지 본다.
 */
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
    "METRICS_PORT=0",
    "MARKET_DATA_APP_KEY_REF=leak-canary-key-ref",
    "MARKET_DATA_APP_SECRET_REF=leak-canary-secret-ref"
})
class LeakScanIT extends ApiIntegrationTest {

    private static final Pattern FORBIDDEN_FIELD = Pattern.compile(
            ".*(password|passwd|secret|tokenhash|appkey|apikey|objectkey|authorizationversion|emailnormalized|"
                    + "frameworksession|storagekey|sha256).*");

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MetricsServer metrics;

    private final List<String> bodies = new ArrayList<>();

    private ApiClient.Response seen(ApiClient.Response response) {
        bodies.add(response.body().toString());
        checkFields(response.body(), "$");
        return response;
    }

    private static void checkFields(JsonNode node, String path) {
        node.properties().forEach(field -> {
            assertThat(FORBIDDEN_FIELD.matcher(field.getKey().toLowerCase(Locale.ROOT)).matches())
                    .as("응답에 내부 필드가 있다: %s.%s", path, field.getKey()).isFalse();
            checkFields(field.getValue(), path + "." + field.getKey());
        });
        if (node.isArray()) {
            node.forEach(item -> checkFields(item, path + "[]"));
        }
    }

    @Test
    @DisplayName("AT-59 비밀번호·토큰·세션·금융 값·시세 키 참조가 로그와 지표에 없고, 응답에 내부 필드가 없다")
    void at59_noSecretsOrFinancialDataInLogsMetricsOrResponses(CapturedOutput output) throws Exception {
        LedgerFixture.ensureInstruments(jdbc);
        String email = verifiedUser();
        String verificationToken = mailbox.verificationToken(email);
        ApiClient client = loggedIn(email);
        String takenNickname = uniqueNickname();
        browser().post("/users", signUpBody(uniqueEmail(), takenNickname));

        String account = LedgerFixture.createAccount(client, "누출검사계좌");
        LedgerFixture.recordOk(client, LedgerFixture.cashIn(account, "918273645"));
        Map<String, Object> withNote = LedgerFixture.buy(account, LedgerFixture.X, "137", "54321");
        withNote.put("note", "누출검사메모");
        LedgerFixture.recordOk(client, withNote);
        String portfolio = seen(client.send("POST", "/portfolios", Map.of("name", "누출검사포트폴리오"),
                Map.of("Idempotency-Key", LedgerFixture.key()))).data().path("portfolioId").asString();
        String draftPath = "/portfolios/" + portfolio + "/plan-draft";
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("targets", List.of(Map.of("key", "CASH:KRW", "targetWeightPct", "100")));
        plan.put("reportTitle", "누출검사제목");
        plan.put("thesisMarkdown", "## 목차\n누출검사본문");
        plan.put("changeReason", "누출검사이유");
        ApiClient.Response saved = seen(client.send("PUT", draftPath, plan,
                Map.of("If-Match", client.get(draftPath).etag())));
        seen(client.send("POST", "/portfolios/" + portfolio + "/plans", null,
                Map.of("If-Match", saved.etag(), "Idempotency-Key", LedgerFixture.key())));

        // 실패 경로: 예외 메시지에 입력값이 섞이기 쉬운 곳.
        seen(LedgerFixture.record(client, LedgerFixture.sell(account, LedgerFixture.X, "99999999", "1")));
        seen(LedgerFixture.record(client, Map.of("accountId", account, "entryType", "누출검사유형")));
        seen(client.sendWithoutCsrf("POST", "/accounts", Map.of("name", "누출검사계좌")));
        seen(browser().post("/sessions", Map.of("email", email, "password", "누출검사 틀린 비밀번호")));
        seen(client.send("PATCH", "/me", Map.of("nickname", takenNickname), Map.of("If-Match", client.get("/me").etag())));
        client.post("/password-reset-requests", Map.of("email", email));
        String resetToken = mailbox.resetToken(email);
        seen(browser().post("/password-resets", Map.of("token", "누출검사토큰", "newPassword", "누출검사 새 비밀번호")));

        for (String path : List.of("/me", "/me/sessions", "/accounts", "/accounts/" + account, "/asset-slots", "/assets",
                "/transactions?accountId=" + account, "/instruments?q=KH", "/market-data/status", "/portfolios",
                "/portfolios/" + portfolio, "/portfolios/" + portfolio + "/plans", "/portfolios/" + portfolio + "/plans/1",
                "/portfolios/" + portfolio + "/plans/1/report", "/portfolios/" + portfolio + "/reviews",
                "/portfolios/" + portfolio + "/snapshots", "/reports", "/shared-reports", "/report-tags", "/posts", "/me/blocks",
                "/me/badge-preferences", "/no-such-path")) {
            seen(client.get(path));
        }

        HttpResponse<String> scraped = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + metrics.port() + MetricsServer.PATH)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(scraped.statusCode()).isEqualTo(200);
        assertThat(scraped.body()).contains("authentication_failed_total", "authorization_denied_total");

        String hash = jdbc.sql("SELECT password_hash FROM app_user WHERE email = ?").param(email).query(String.class).single();
        String userId = client.get("/me").data().path("id").asString();
        List<String> secrets = List.of(PASSWORD, "누출검사 틀린 비밀번호", "누출검사 새 비밀번호", verificationToken, resetToken,
                "누출검사토큰", client.sessionCookie(), hash, "$argon2", "leak-canary-key-ref", "leak-canary-secret-ref",
                KharmineDb.password());
        List<String> personal = List.of(email, takenNickname, "918273645", "54321", "누출검사", account);
        String logs = output.getAll();
        for (String value : secrets) {
            assertThat(logs.contains(value)).as("로그에 비밀값: %s…", value.substring(0, 4)).isFalse();
            assertThat(bodies).as("응답에 비밀값").noneMatch(body -> body.contains(value));
            assertThat(scraped.body()).doesNotContain(value);
        }
        for (String value : personal) {
            assertThat(logs.lines().filter(line -> line.contains(value))).as("로그에 개인·금융 값").isEmpty();
            assertThat(scraped.body()).doesNotContain(value);
        }
        assertThat(scraped.body()).as("지표 라벨에 사용자 ID가 없다").doesNotContain(userId);
    }

    @Test
    @DisplayName("지표는 관리 포트에서만 나온다")
    void metricsAreOnlyOnTheManagementPort() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> onServicePort = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + MetricsServer.PATH)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(onServicePort.statusCode()).isEqualTo(401);
        assertThat(onServicePort.body()).doesNotContain("jvm_");
        HttpResponse<String> otherPath = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + metrics.port() + "/actuator/env")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(otherPath.statusCode()).isEqualTo(404);
    }

    /** DB 비밀번호는 Testcontainers가 정한 값이다. 너무 짧은 기본값("test")이면 로그의 다른 단어와 겹치므로 구분되게 감싼다. */
    private static final class KharmineDb {

        static String password() {
            return "password=" + com.kharmine.common.testsupport.KharmineMySql.password();
        }
    }
}
