package com.kharmine.common.integrations.marketdata.ls;

import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * LS증권 OPEN API 호출 (ARCH 8.1). 토큰 발급·재발급, TR별 호출 간격, 오류 분류를 맡는다.
 *
 * <p>{@link Tr}에 적은 TR 가운데 만들 때 허용한 것만 부를 수 있다. 운영자 키로는 시세만, 사용자가 넣은 키로는
 * 잔고만 읽는다. 주문 TR은 없다. 키·토큰·응답 원문은 로그와 예외에 넣지 않는다.
 */
class LsSecClient {

    /** 쓰는 TR 전부. 초당 한도는 공식 TR 명세(tr-guides.json, 2026-12-23판)의 transactionPerSec. */
    enum Tr {
        DOMESTIC_PRICE("t1102", "/stock/market-data", 10),
        DOMESTIC_MASTER("t8436", "/stock/etc", 2),
        EXCHANGE_RATE("t3521", "/stock/investinfo", 1),
        OVERSEAS_PRICE("g3101", "/overseas-stock/market-data", 10),
        OVERSEAS_MASTER("g3190", "/overseas-stock/market-data", 10),
        DOMESTIC_DAILY("t8410", "/stock/chart", 1),
        OVERSEAS_DAILY("g3204", "/overseas-stock/chart", 1),
        DOMESTIC_BALANCE("t0424", "/stock/accno", 2),
        OVERSEAS_BALANCE("COSOQ00201", "/overseas-stock/accno", 1);

        final String code;
        private final String path;
        private final Duration interval;

        Tr(String code, String path, int perSecond) {
            this.code = code;
            this.path = path;
            this.interval = Duration.ofMillis(1000L / perSecond);
        }
    }

    static final Set<Tr> ACCOUNT_TRS = Set.of(Tr.DOMESTIC_BALANCE, Tr.OVERSEAS_BALANCE);
    static final Set<Tr> MARKET_DATA_TRS = Set.of(
            Tr.DOMESTIC_PRICE, Tr.DOMESTIC_MASTER, Tr.EXCHANGE_RATE, Tr.OVERSEAS_PRICE, Tr.OVERSEAS_MASTER,
            Tr.DOMESTIC_DAILY, Tr.OVERSEAS_DAILY);

    /** {@code continuationKey}는 이어지는 쪽이 있을 때만 값이 있다. */
    record Reply(JsonNode body, String continuationKey) {
    }

    /** 이 토큰이 거부됐다. 새로 발급해 한 번만 다시 부른다. */
    private static final class TokenRejected extends Exception {
        private static final long serialVersionUID = 1L;

        TokenRejected() {
            super(null, null, false, false);
        }
    }

    private record Token(String value, Instant expiresAt) {
    }

    private static final class Pace {
        /** 화면 요청과 전체 갱신이 번갈아 쓰도록 먼저 온 순서를 지킨다. */
        private final ReentrantLock turn = new ReentrantLock(true);
        private Instant nextAllowed = Instant.EPOCH;
    }

    private static final Logger log = LoggerFactory.getLogger(LsSecClient.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(30);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 공식 안내: 토큰은 다음 날 07시까지 유효하다. */
    private static final LocalTime TOKEN_CUTOFF = LocalTime.of(7, 0);
    private static final Duration TOKEN_MARGIN = Duration.ofMinutes(1);
    /** IGW00121 유효하지 않은 token(실제 응답으로 확인), IGW00123 만료(공개 자료). */
    private static final Set<String> TOKEN_CODES = Set.of("IGW00121", "IGW00122", "IGW00123");
    /** 초당 거래건수 초과(공개 자료). */
    private static final String RATE_LIMIT_CODE = "IGW00201";

    private final URI baseUrl;
    private final String appKey;
    private final String appSecret;
    private final Set<Tr> allowed;
    private final Clock clock;
    private final Sleeper sleeper;
    private final HttpClient http;
    private final JsonMapper json;
    private final Map<Tr, Pace> paces;
    private final Object tokenLock = new Object();
    private Token token;

    LsSecClient(URI baseUrl, String appKey, String appSecret, Set<Tr> allowed, Clock clock, Sleeper sleeper) {
        this.baseUrl = baseUrl;
        this.appKey = appKey;
        this.appSecret = appSecret;
        this.allowed = allowed;
        this.clock = clock;
        this.sleeper = sleeper;
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        // 가격을 double로 읽지 않는다(INV-14).
        this.json = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
        this.paces = new java.util.EnumMap<>(Tr.class);
        for (Tr tr : Tr.values()) {
            paces.put(tr, new Pace());
        }
    }

    /** @param continuationKey 첫 쪽이면 null */
    Reply call(Tr tr, Map<String, Object> inBlock, String continuationKey) {
        if (!allowed.contains(tr)) {
            throw new IllegalStateException("TR " + tr.code + " is not allowed for this key");
        }
        String block = tr == Tr.OVERSEAS_BALANCE ? "InBlock1" : "InBlock";
        String body = json.writeValueAsString(Map.of(tr.code + block, inBlock));
        String current = token(null);
        try {
            return paced(tr, body, continuationKey, current);
        } catch (TokenRejected first) {
            try {
                return paced(tr, body, continuationKey, token(current));
            } catch (TokenRejected second) {
                log.error("LS token rejected again after reissue. tr={}", tr.code);
                throw new MarketDataException(Kind.AUTH_FAILED, 0);
            }
        }
    }

    /** 같은 TR은 한 번에 하나만, 앞 응답을 받은 뒤 한도 간격을 두고 부른다. */
    private Reply paced(Tr tr, String body, String continuationKey, String bearer) throws TokenRejected {
        Pace pace = paces.get(tr);
        pace.turn.lock();
        try {
            Duration wait = Duration.between(clock.instant(), pace.nextAllowed);
            if (wait.isPositive()) {
                sleeper.sleep(wait);
            }
            try {
                return send(tr, body, continuationKey, bearer);
            } finally {
                pace.nextAllowed = clock.instant().plus(tr.interval);
            }
        } finally {
            pace.turn.unlock();
        }
    }

    private Reply send(Tr tr, String body, String continuationKey, String bearer) throws TokenRejected {
        HttpResponse<String> response = exchange(HttpRequest.newBuilder(baseUrl.resolve(tr.path))
                .timeout(RESPONSE_TIMEOUT)
                .header("content-type", "application/json; charset=utf-8")
                .header("authorization", "Bearer " + bearer)
                .header("tr_cd", tr.code)
                .header("tr_cont", continuationKey == null ? "N" : "Y")
                .header("tr_cont_key", continuationKey == null ? "" : continuationKey)
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build());
        JsonNode parsed = parse(response.body());
        String code = parsed == null ? "" : parsed.path("rsp_cd").asString("");
        if (TOKEN_CODES.contains(code) || response.statusCode() == 401) {
            throw new TokenRejected();
        }
        requireUsable(tr.code, response, code);
        if (parsed == null) {
            log.warn("LS response is not JSON. tr={}", tr.code);
            throw new MarketDataException(Kind.SERVER_ERROR, 0);
        }
        boolean more = "Y".equals(response.headers().firstValue("tr_cont").orElse("N").strip());
        return new Reply(parsed, more ? response.headers().firstValue("tr_cont_key").orElse("") : null);
    }

    /** @param rejected 방금 거부된 토큰. 다른 스레드가 이미 새로 받았으면 그것을 쓴다 */
    private String token(String rejected) {
        synchronized (tokenLock) {
            boolean usable = token != null && clock.instant().isBefore(token.expiresAt())
                    && !token.value().equals(rejected);
            if (!usable) {
                token = null;
                token = issue();
            }
            return token.value();
        }
    }

    private Token issue() {
        Instant now = clock.instant();
        String form = "grant_type=client_credentials&appkey=" + encode(appKey) + "&appsecretkey=" + encode(appSecret)
                + "&scope=oob";
        HttpResponse<String> response = exchange(HttpRequest.newBuilder(baseUrl.resolve("/oauth2/token"))
                .timeout(RESPONSE_TIMEOUT)
                .header("content-type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build());
        JsonNode parsed = parse(response.body());
        String code = parsed == null ? "" : parsed.path("error_code").asString(parsed.path("rsp_cd").asString(""));
        int status = response.statusCode();
        if (status == 400 || status == 401 || status == 403) {
            log.error("LS token request refused. status={} code={}", status, safe(code));
            throw new MarketDataException(Kind.AUTH_FAILED, 0);
        }
        requireUsable("token", response, code);
        String value = parsed == null ? "" : parsed.path("access_token").asString("");
        if (value.isBlank()) {
            log.warn("LS token response has no token. code={}", safe(code));
            throw new MarketDataException(Kind.SERVER_ERROR, 0);
        }
        // 명세는 expire_in, 안내 예시는 expires_in이다. 둘 다 읽고, 다음 07시(KST)를 넘기지 않는다.
        long seconds = parsed.path("expires_in").asLong(parsed.path("expire_in").asLong(0));
        ZonedDateTime local = now.atZone(KST);
        ZonedDateTime cutoff = local.with(TOKEN_CUTOFF);
        Instant expiresAt = (local.isBefore(cutoff) ? cutoff : cutoff.plusDays(1)).toInstant();
        if (seconds > 0 && now.plusSeconds(seconds).isBefore(expiresAt)) {
            expiresAt = now.plusSeconds(seconds);
        }
        log.info("LS token issued.");
        return new Token(value, expiresAt.minus(TOKEN_MARGIN));
    }

    private void requireUsable(String what, HttpResponse<String> response, String code) {
        int status = response.statusCode();
        if (status == 200 && !RATE_LIMIT_CODE.equals(code)) {
            return;
        }
        log.warn("LS call failed. tr={} status={} code={}", what, status, safe(code));
        if (status == 429 || RATE_LIMIT_CODE.equals(code)) {
            throw new MarketDataException(Kind.RATE_LIMITED, retryAfter(response));
        }
        if (status == 403) {
            throw new MarketDataException(Kind.AUTH_FAILED, 0);
        }
        throw new MarketDataException(Kind.SERVER_ERROR, 0);
    }

    private HttpResponse<String> exchange(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (java.net.http.HttpTimeoutException e) {
            throw new MarketDataException(Kind.TIMEOUT, 0);
        } catch (IOException e) {
            log.warn("LS connection failed. type={}", e.getClass().getSimpleName());
            throw new MarketDataException(Kind.SERVER_ERROR, 0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MarketDataException(Kind.TIMEOUT, 0);
        }
    }

    private JsonNode parse(String body) {
        try {
            JsonNode node = json.readTree(body);
            return node != null && node.isObject() ? node : null;
        } catch (JacksonException e) {
            return null;
        }
    }

    private static long retryAfter(HttpResponse<String> response) {
        String value = response.headers().firstValue("Retry-After").orElse("").strip();
        return value.matches("\\d{1,3}") ? Long.parseLong(value) : 1;
    }

    /** 응답이 준 코드는 코드 모양일 때만 로그에 남긴다. */
    private static String safe(String code) {
        return code.matches("[A-Za-z0-9]{1,16}") ? code : "-";
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
