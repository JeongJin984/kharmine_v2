package com.kharmine.core.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** AI 연결 키 관리 API (AT-102, AT-103). 키로 쓰는 쪽은 mcp 모듈의 McpServerIT가 본다. */
class AiAccessKeyIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    AiAccessKeyService keys;

    private static ApiClient.Response create(ApiClient client, String name) {
        return client.post("/me/ai-keys", Map.of("name", name));
    }

    /** 로그인만으로는 키를 만들 수 없다. 비밀번호를 다시 확인한다. */
    private ApiClient reauthenticated(String email) {
        ApiClient client = loggedIn(email);
        assertThat(client.post("/reauthentications", Map.of("password", PASSWORD)).status()).isLessThan(300);
        return client;
    }

    @Test
    @DisplayName("AT-102 키 원문은 만들 때 한 번만 나오고 해시만 저장된다. 재인증이 필요하고, 다섯 개까지, 본인 것만 지운다")
    void at102_keyIsShownOnceAndStoredAsHash() {
        ApiClient alice = loggedIn(verifiedUser());
        assertThat(create(alice, "노트북").errorCode()).isEqualTo("REAUTHENTICATION_REQUIRED");
        assertThat(alice.post("/reauthentications", Map.of("password", PASSWORD)).status()).isLessThan(300);

        assertThat(create(alice, "  ").status()).isEqualTo(400);
        ApiClient.Response created = create(alice, "노트북");
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.header("Cache-Control")).contains("no-store");
        String key = created.data().path("key").asString();
        assertThat(key).startsWith("khm_").hasSizeGreaterThan(40);

        ApiClient.Response listed = alice.get("/me/ai-keys");
        assertThat(listed.body().toString()).doesNotContain(key).contains("노트북");
        assertThat(listed.data().path("items").get(0).path("hint").asString()).isEqualTo(key.substring(key.length() - 4));
        assertThat(columnsContaining(key)).isEmpty();
        assertThat(columnsContaining(OneTimeTokens.hash(key))).containsExactly("ai_access_key.key_hash");

        for (int i = 2; i <= 5; i++) {
            assertThat(create(alice, "키 " + i).status()).isEqualTo(201);
        }
        assertThat(create(alice, "여섯째").errorCode()).isEqualTo("AI_KEY_LIMIT_EXCEEDED");

        String id = created.data().path("item").path("id").asString();
        assertThat(loggedIn(verifiedUser()).delete("/me/ai-keys/" + id).status()).isEqualTo(404);
        assertThat(keys.authenticate(key)).isPresent();
        assertThat(alice.delete("/me/ai-keys/" + id).status()).isEqualTo(204);
        assertThat(keys.authenticate(key)).isEmpty();
        assertThat(alice.delete("/me/ai-keys/" + UUID.randomUUID()).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("AT-103 키로는 REST API에 들어갈 수 없다. 90일 뒤 만료되고 비밀번호를 재설정하면 모두 지워진다")
    void at103_keyDoesNotOpenTheRestApiAndDiesWithExpiryOrPasswordReset() throws Exception {
        String email = verifiedUser();
        String key = create(reauthenticated(email), "키").data().path("key").asString();
        try (HttpClient http = HttpClient.newHttpClient()) {
            for (String path : List.of("/api/v1/me", "/api/v1/portfolios", "/api/v1/me/ai-keys", "/mcp")) {
                int status = http.send(
                                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                                        .header("Authorization", "Bearer " + key).build(),
                                HttpResponse.BodyHandlers.discarding())
                        .statusCode();
                assertThat(status).as(path).isEqualTo(401);
            }
        }
        assertThat(keys.authenticate(key)).isPresent();

        ApiClient anonymous = browser();
        anonymous.post("/password-reset-requests", Map.of("email", email));
        assertThat(anonymous.post("/password-resets",
                        Map.of("token", mailbox.resetToken(email), "newPassword", "another passphrase 9999")).status())
                .isLessThan(300);
        assertThat(keys.authenticate(key)).isEmpty();

        String other = create(reauthenticated(verifiedUser()), "만료").data().path("key").asString();
        clock.advance(Duration.ofDays(90).minusMinutes(1));
        assertThat(keys.authenticate(other)).isPresent();
        clock.advance(Duration.ofMinutes(1));
        assertThat(keys.authenticate(other)).isEmpty();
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
}
