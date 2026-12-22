package com.kharmine.admin.support;

import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 실제 HTTP로 Admin 화면을 여는 테스트 브라우저. 쿠키를 보관하고, 리다이렉트는 따라가지 않고 그대로 돌려준다.
 * 폼 제출 전에는 화면에서 CSRF 숨김 필드를 읽는다.
 */
public final class AdminBrowser {

    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\"\\s+value=\"([^\"]+)\"");
    private static final Pattern SUBMIT_TOKEN = Pattern.compile("name=\"submitToken\"\\s+value=\"([^\"]+)\"");

    public record Page(int status, String body, String location) {
    }

    private final HttpClient http = HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final String baseUrl;

    public AdminBrowser(int port) {
        this.baseUrl = "http://127.0.0.1:" + port;
    }

    public Page get(String path) {
        return send(HttpRequest.newBuilder(URI.create(baseUrl + path)).GET());
    }

    /**
     * {@code formPage}를 열어 CSRF 토큰(과 있으면 일회용 제출 토큰)을 읽은 뒤 {@code action}으로 폼을 보낸다.
     * {@code fields}에 submitToken이 있으면 그 값을 쓴다.
     */
    public Page submit(String formPage, String action, Map<String, String> fields) {
        String body = get(formPage).body();
        Matcher matcher = CSRF_FIELD.matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("No CSRF field on " + formPage);
        }
        Map<String, String> all = new java.util.LinkedHashMap<>(fields);
        Matcher token = SUBMIT_TOKEN.matcher(body);
        if (!all.containsKey("submitToken") && token.find()) {
            all.put("submitToken", token.group(1));
        }
        return post(action, all, matcher.group(1));
    }

    /** 화면에 있는 일회용 제출 토큰. 없으면 null. */
    public static String submitToken(String body) {
        Matcher token = SUBMIT_TOKEN.matcher(body);
        return token.find() ? token.group(1) : null;
    }

    /** 화면에 있는 CSRF 토큰. */
    public static String csrf(String body) {
        Matcher matcher = CSRF_FIELD.matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("No CSRF field");
        }
        return matcher.group(1);
    }

    /** CSRF 토큰 없이(또는 주어진 값으로) 폼을 보낸다. */
    public Page post(String action, Map<String, String> fields, String csrfToken) {
        Map<String, String> all = new java.util.LinkedHashMap<>(fields);
        if (csrfToken != null) {
            all.put("_csrf", csrfToken);
        }
        String form = all.entrySet().stream()
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(Collectors.joining("&"));
        return send(HttpRequest.newBuilder(URI.create(baseUrl + action))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8)));
    }

    /**
     * 같은 이름의 필드를 여러 번 보내야 할 때(체크박스). {@code repeated}는 이름·값을 번갈아 넣은 배열이다.
     */
    public Page postRaw(String action, Map<String, String> fields, String[] repeated, String csrfToken) {
        StringBuilder form = new StringBuilder();
        fields.forEach((name, value) -> append(form, name, value));
        for (int i = 0; i + 1 < repeated.length; i += 2) {
            append(form, repeated[i], repeated[i + 1]);
        }
        if (csrfToken != null) {
            append(form, "_csrf", csrfToken);
        }
        return send(HttpRequest.newBuilder(URI.create(baseUrl + action))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8)));
    }

    private static void append(StringBuilder form, String name, String value) {
        if (!form.isEmpty()) {
            form.append('&');
        }
        form.append(encode(name)).append('=').append(encode(value));
    }

    public Page login(String email, String password) {
        return submit("/admin/login", "/admin/login", Map.of("email", email, "password", password));
    }

    private Page send(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = http.send(
                    request.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0) Chrome/130.0 Safari/537.36").build(),
                    HttpResponse.BodyHandlers.ofString());
            return new Page(
                    response.statusCode(),
                    response.body() == null ? "" : response.body(),
                    response.headers().firstValue("Location").orElse(null));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
