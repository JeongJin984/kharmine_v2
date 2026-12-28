package com.kharmine.core.support;

import com.kharmine.core.contract.ApiContract;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 실제 HTTP로 API를 부르는 테스트 클라이언트. 브라우저처럼 쿠키를 보관하고, 변경 요청 전에 CSRF 토큰을 받는다.
 * 인스턴스 하나가 브라우저 하나(세션 하나)에 해당한다.
 */
public final class ApiClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Response(int status, JsonNode body, HttpHeaders headers) {

        public String errorCode() {
            return body.path("error").path("code").asString("");
        }

        public JsonNode data() {
            return body.path("data");
        }

        public String header(String name) {
            return headers.firstValue(name).orElse(null);
        }

        public String etag() {
            return header("ETag");
        }
    }

    private final CookieManager cookies = new CookieManager();
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    private final String baseUrl;

    public ApiClient(int port) {
        this.baseUrl = "http://127.0.0.1:" + port + "/api/v1";
    }

    public Response get(String path) {
        return send("GET", path, null, Map.of(), false);
    }

    /** CSRF 토큰을 새로 받아 함께 보낸다. */
    public Response post(String path, Object body) {
        return send("POST", path, body, Map.of(), true);
    }

    public Response put(String path, Object body) {
        return send("PUT", path, body, Map.of(), true);
    }

    public Response patch(String path, Object body, Map<String, String> headers) {
        return send("PATCH", path, body, headers, true);
    }

    public Response delete(String path) {
        return send("DELETE", path, null, Map.of(), true);
    }

    /** CSRF 토큰과 추가 헤더(Idempotency-Key, If-Match 등)를 함께 보낸다. */
    public Response send(String method, String path, Object body, Map<String, String> headers) {
        return send(method, path, body, headers, true);
    }

    /** 헤더를 그대로 보낸다(CSRF 토큰을 새로 받지 않는다). 미리 받은 토큰으로 동시에 보낼 때 쓴다. */
    public Response sendPrepared(String method, String path, Object body, Map<String, String> headers) {
        return send(method, path, body, headers, false);
    }

    /** CSRF 토큰 없이 보낸다. */
    public Response sendWithoutCsrf(String method, String path, Object body) {
        return send(method, path, body, Map.of(), false);
    }

    /** 주어진 CSRF 토큰으로 보낸다(오래된 토큰 검증용). */
    public Response sendWithCsrf(String method, String path, Object body, String csrfToken) {
        return send(method, path, body, Map.of("X-CSRF-TOKEN", csrfToken), false);
    }

    public String csrfToken() {
        return get("/csrf-token").data().path("token").asString();
    }

    /** 세션 쿠키 값. 없으면 null. */
    public String sessionCookie() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("KHARMINE_SESSION"))
                .map(HttpCookie::getValue)
                .findFirst()
                .orElse(null);
    }

    private Response send(String method, String path, Object body, Map<String, String> headers, boolean withCsrf) {
        Map<String, String> all = new LinkedHashMap<>(headers);
        if (withCsrf) {
            all.put("X-CSRF-TOKEN", csrfToken());
        }
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .method(method, publisher)
                .header("Accept", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0) Chrome/130.0 Safari/537.36");
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        all.forEach(request::header);
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            String text = response.body();
            JsonNode json = text == null || text.isBlank() ? JSON.createObjectNode() : JSON.readTree(text);
            // 모든 API 테스트가 계약 테스트를 겸한다(docs/openapi.yaml).
            ApiContract.verify(method, path, response.statusCode(), json);
            return new Response(response.statusCode(), json, response.headers());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
