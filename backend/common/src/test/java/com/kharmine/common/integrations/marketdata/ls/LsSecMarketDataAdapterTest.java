package com.kharmine.common.integrations.marketdata.ls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PricePolicy;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * LS 어댑터 계약 테스트(가짜 서버). 요청·응답 모양은 공식 TR 명세(tr-guides.json)를 따른다.
 * 실제 서버 확인은 {@link LsSecLiveContractTest}가 운영자 키로 따로 한다.
 */
class LsSecMarketDataAdapterTest {

    private static final String KEY = "test-app-key";
    private static final String SECRET = "test-app-secret";
    private static final Currency KRW = Currency.getInstance("KRW");
    private static final PricePolicy LAST = new PricePolicy(PriceType.LAST);

    private record Request(String path, String trCode, String authorization, String continuationKey, String body) {
    }

    private record Answer(int status, String body, Map<String, String> headers) {
    }

    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-12-28T03:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public synchronized Instant instant() {
            return now;
        }

        synchronized void advance(Duration duration) {
            now = now.plus(duration);
        }
    }

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Map<String, Deque<Answer>> answers = new HashMap<>();
    private final List<Duration> slept = new ArrayList<>();
    private final TestClock clock = new TestClock();
    private HttpServer server;
    private int issued;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private synchronized void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String tr = exchange.getRequestHeaders().getFirst("tr_cd");
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Request(path, tr, exchange.getRequestHeaders().getFirst("authorization"),
                exchange.getRequestHeaders().getFirst("tr_cont_key"), body));
        Deque<Answer> queue = answers.get(tr == null ? "token" : tr);
        Answer answer;
        if (queue != null && !queue.isEmpty()) {
            answer = queue.size() > 1 ? queue.poll() : queue.peek();
        } else if (tr == null) {
            issued++;
            answer = new Answer(200, "{\"access_token\":\"token-" + issued + "\",\"expires_in\":86400}", Map.of());
        } else {
            answer = new Answer(500, "{}", Map.of());
        }
        answer.headers().forEach(exchange.getResponseHeaders()::add);
        byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(answer.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /** 순서대로 답하고, 마지막 답은 계속 쓴다. */
    private void answer(String tr, Answer... list) {
        answers.put(tr, new ArrayDeque<>(List.of(list)));
    }

    private static Answer ok(String body) {
        return new Answer(200, body, Map.of());
    }

    private static Answer price(String code, String price) {
        return ok("{\"rsp_cd\":\"00000\",\"rsp_msg\":\"ok\",\"t1102OutBlock\":{\"hname\":\"종목\",\"shcode\":\"" + code
                + "\",\"price\":" + price + "}}");
    }

    private LsSecMarketDataAdapter adapter(boolean overseas) {
        return new LsSecMarketDataAdapter(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), KEY, SECRET, overseas, clock,
                duration -> {
                    slept.add(duration);
                    clock.advance(duration);
                });
    }

    private static InstrumentRef krx(String code) {
        return new InstrumentRef(UUID.randomUUID(), code, "XKRX", code);
    }

    private static Set<InstrumentRef> refs(InstrumentRef... refs) {
        return new LinkedHashSet<>(List.of(refs));
    }

    private List<Request> calls(String tr) {
        return requests.stream().filter(request -> tr.equals(request.trCode())).toList();
    }

    @Test
    @DisplayName("국내 현재가: 명세대로 부르고, 문자열로 와도 Decimal 그대로 읽는다")
    void readsDomesticPrice() {
        answer("t1102", price("005930", "71300"), price("0000D0", "\"10250.5\""));
        InstrumentRef a = krx("005930");
        InstrumentRef b = krx("0000D0");
        PriceResult result = adapter(false).getPrices(refs(a, b), clock.instant(), LAST);

        assertThat(result.missing()).isEmpty();
        assertThat(result.items()).extracting(PriceResult.Item::price)
                .containsExactly(new BigDecimal("71300"), new BigDecimal("10250.5"));
        assertThat(result.items()).allSatisfy(item -> {
            assertThat(item.currency()).isEqualTo(KRW);
            assertThat(item.priceType()).isEqualTo(PriceType.LAST);
            assertThat(item.asOf()).isBeforeOrEqualTo(clock.instant());
        });
        Request token = requests.getFirst();
        assertThat(token.path()).isEqualTo("/oauth2/token");
        assertThat(token.body()).isEqualTo(
                "grant_type=client_credentials&appkey=" + KEY + "&appsecretkey=" + SECRET + "&scope=oob");
        Request first = calls("t1102").getFirst();
        assertThat(first.path()).isEqualTo("/stock/market-data");
        assertThat(first.authorization()).isEqualTo("Bearer token-1");
        // 토큰은 한 번만 받는다.
        assertThat(issued).isEqualTo(1);
    }

    @Test
    @DisplayName("AT-55 INV-11 요청에는 종목 코드만 있고 내부 종목 ID도 보내지 않는다")
    void sendsOnlyTheInstrumentCode() {
        answer("t1102", price("005930", "71300"));
        InstrumentRef ref = krx("005930");
        adapter(false).getPrices(refs(ref), clock.instant(), LAST);
        assertThat(calls("t1102").getFirst().body())
                .contains("\"shcode\":\"005930\"", "\"exchgubun\":\"K\"")
                .doesNotContain(ref.instrumentId().toString())
                .hasSizeLessThan(80);
    }

    @Test
    @DisplayName("INV-06 0원·다른 종목·빈 응답은 가격이 되지 않는다")
    void neverInventsAPrice() {
        answer("t1102", price("000001", "0"), price("999999", "100"),
                ok("{\"rsp_cd\":\"00000\",\"t1102OutBlock\":{\"hname\":\"\",\"shcode\":\"\",\"price\":0}}"),
                ok("{\"rsp_cd\":\"IGW40014\",\"rsp_msg\":\"x\"}"));
        PriceResult result = adapter(false).getPrices(
                refs(krx("000001"), krx("000002"), krx("000003"), krx("000004")), clock.instant(), LAST);
        assertThat(result.items()).isEmpty();
        assertThat(result.missing()).extracting(PriceResult.Missing::reason)
                .containsExactly("NO_PRICE", "NO_PRICE", "UNKNOWN_INSTRUMENT", "NO_PRICE");
    }

    @Test
    @DisplayName("거부된 토큰은 새로 받아 한 번만 다시 부르고, 또 거부되면 키 인증 실패다")
    void reissuesARejectedTokenOnce() {
        Answer rejected = new Answer(500, "{\"rsp_cd\":\"IGW00121\",\"rsp_msg\":\"x\"}", Map.of());
        answer("t1102", rejected, price("005930", "71300"));
        LsSecMarketDataAdapter adapter = adapter(false);
        assertThat(adapter.getPrices(refs(krx("005930")), clock.instant(), LAST).items()).hasSize(1);
        assertThat(calls("t1102")).extracting(Request::authorization)
                .containsExactly("Bearer token-1", "Bearer token-2");

        answer("t1102", rejected);
        assertThatThrownBy(() -> adapter.getPrices(refs(krx("005930")), clock.instant(), LAST))
                .isInstanceOfSatisfying(MarketDataException.class, e -> assertThat(e.kind()).isEqualTo(Kind.AUTH_FAILED));
        assertThat(issued).isEqualTo(3);
    }

    @Test
    @DisplayName("AT-59 잘못된 키는 다시 시도하지 않는 인증 실패이고, 예외에 키가 없다")
    void refusedKeyIsAnAuthFailureWithoutSecrets() {
        answer("token", new Answer(403, "{\"error_description\":\"" + KEY + "\",\"error_code\":\"IGW00103\"}", Map.of()));
        assertThatThrownBy(() -> adapter(false).getPrices(refs(krx("005930")), clock.instant(), LAST))
                .isInstanceOfSatisfying(MarketDataException.class, e -> assertThat(e.kind()).isEqualTo(Kind.AUTH_FAILED))
                .hasMessageNotContaining(KEY)
                .hasMessageNotContaining(SECRET);
        assertThat(calls("t1102")).isEmpty();
    }

    @Test
    @DisplayName("토큰은 07시(KST)를 넘겨 쓰지 않는다")
    void renewsTheTokenAtSevenInSeoul() {
        answer("t1102", price("005930", "71300"));
        LsSecMarketDataAdapter adapter = adapter(false);
        adapter.getPrices(refs(krx("005930")), clock.instant(), LAST);
        // 12:00 KST에 받은 토큰: 다음 날 06:50은 그대로, 07:00에는 새로 받는다. 24시간이 지나기 전이다.
        clock.advance(Duration.ofMinutes(18 * 60 + 50));
        adapter.getPrices(refs(krx("005930")), clock.instant(), LAST);
        assertThat(issued).isEqualTo(1);
        clock.advance(Duration.ofMinutes(10));
        adapter.getPrices(refs(krx("005930")), clock.instant(), LAST);
        assertThat(issued).isEqualTo(2);
    }

    @Test
    @DisplayName("한도 초과는 RATE_LIMITED, 일부만 받았으면 나머지를 일시 실패로 돌려준다")
    void reportsRateLimitsAndKeepsWhatArrived() {
        Answer limited = new Answer(500, "{\"rsp_cd\":\"IGW00201\",\"rsp_msg\":\"x\"}", Map.of());
        answer("t1102", limited);
        assertThatThrownBy(() -> adapter(false).getPrices(refs(krx("005930")), clock.instant(), LAST))
                .isInstanceOfSatisfying(MarketDataException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.RATE_LIMITED);
                    assertThat(e.retryAfterSeconds()).isEqualTo(1);
                });

        requests.clear();
        answer("t1102", price("000001", "100"), limited);
        PriceResult result = adapter(false).getPrices(
                refs(krx("000001"), krx("000002"), krx("000003")), clock.instant(), LAST);
        assertThat(result.items()).hasSize(1);
        assertThat(result.missing()).extracting(PriceResult.Missing::reason)
                .containsExactly(PriceResult.TEMPORARY_FAILURE, PriceResult.TEMPORARY_FAILURE);
        // 한도를 넘었으면 남은 종목은 부르지 않는다.
        assertThat(calls("t1102")).hasSize(2);
    }

    @Test
    @DisplayName("한 종목의 서버 오류가 다른 종목을 막지 않는다")
    void oneServerErrorDoesNotStopTheOthers() {
        answer("t1102", new Answer(500, "not json", Map.of()), price("000002", "200"));
        PriceResult result = adapter(false).getPrices(refs(krx("000001"), krx("000002")), clock.instant(), LAST);
        assertThat(result.items()).extracting(PriceResult.Item::price).containsExactly(new BigDecimal("200"));
        assertThat(result.missing()).extracting(PriceResult.Missing::reason)
                .containsExactly(PriceResult.TEMPORARY_FAILURE);
    }

    @Test
    @DisplayName("같은 TR은 한도 간격을 두고 부른다(t1102 초당 10건)")
    void pacesCallsPerTransaction() {
        answer("t1102", price("005930", "71300"));
        adapter(false).getPrices(refs(krx("005930"), krx("005930"), krx("005930")), clock.instant(), LAST);
        assertThat(slept).containsExactly(Duration.ofMillis(100), Duration.ofMillis(100));
    }

    private static Answer rate(String symbol, String close, String date) {
        return ok("{\"rsp_cd\":\"00000\",\"t3521OutBlock\":{\"symbol\":\"" + symbol + "\",\"close\":\"" + close
                + "\",\"date\":\"" + date + "\"}}");
    }

    @Test
    @DisplayName("환율: 원화 직접 고시만 쓴다. 지난 고시일은 그날 끝을 기준시각으로 둔다")
    void readsExchangeRates() {
        answer("t3521", rate("USDKRWSMBS", "1450.00", "20261224"), rate("JPYKRWCOMP", "8.26", "20261228"));
        FxResult result = adapter(false).getFxRates(
                new LinkedHashSet<>(List.of(Currency.getInstance("USD"), Currency.getInstance("JPY"))), KRW,
                clock.instant());
        assertThat(result.missing()).isEmpty();
        Instant endOfChristmasEve = Instant.parse("2026-12-24T14:59:59Z");
        assertThat(result.items().get(0).rate()).isEqualByComparingTo("1450");
        assertThat(result.items().get(0).asOf()).isEqualTo(endOfChristmasEve);
        // 엔은 1엔 값 그대로다. 달러를 거쳐 계산하지 않는다(SPEC 9장).
        assertThat(result.items().get(1).rate()).isEqualByComparingTo("8.26");
        assertThat(result.items().get(1).asOf()).isEqualTo(clock.instant());
        assertThat(calls("t3521")).hasSize(2);
    }

    @Test
    @DisplayName("모르는 통화·다른 심벌·0·고시일 없는 값은 환율이 되지 않는다")
    void neverInventsARate() {
        answer("t3521", rate("USDKRWSMBS", "0", "20261228"));
        LsSecMarketDataAdapter adapter = adapter(false);
        assertThat(adapter.getFxRates(
                Set.of(Currency.getInstance("USD"), Currency.getInstance("GBP")), KRW, clock.instant()).missing())
                .hasSize(2);
        answer("t3521", rate("USDKRWSMBS", "1450", ""));
        assertThat(adapter.getFxRates(Set.of(Currency.getInstance("USD")), KRW, clock.instant()).items()).isEmpty();
        answer("t3521", rate("JPYKRWCOMP", "8.26", "20261228"));
        assertThat(adapter.getFxRates(Set.of(Currency.getInstance("USD")), KRW, clock.instant()).items()).isEmpty();
    }

    @Test
    @DisplayName("국내 종목 목록: 코스피·코스닥을 XKRX로, ETF·ETN을 구분한다")
    void readsDomesticMaster() {
        answer("t8436", ok("""
                {"rsp_cd":"00000","t8436OutBlock":[
                 {"hname":"삼성전자 ","shcode":"005930","expcode":"KR7005930003","etfgubun":"0","gubun":"1"},
                 {"hname":"어떤 ETF","shcode":"069500","expcode":"KR7069500007","etfgubun":"1","gubun":"1"},
                 {"hname":"어떤 ETN","shcode":"500001","expcode":"KRG500000015","etfgubun":"2","gubun":"1"},
                 {"hname":"","shcode":"000000","expcode":"","etfgubun":"0","gubun":"2"}]}"""));
        LsSecMarketDataAdapter adapter = adapter(false);
        InstrumentMasterPage page = adapter.listInstruments("XKRX", null);
        assertThat(page.nextCursor()).isNull();
        assertThat(page.items()).extracting(InstrumentMasterPage.Item::assetType).containsExactly("STOCK", "ETF", "ETN");
        assertThat(page.items().getFirst()).isEqualTo(new InstrumentMasterPage.Item(
                "005930", "XKRX", "005930", "삼성전자", KRW, "STOCK", "KR7005930003"));
        assertThat(calls("t8436").getFirst().body()).contains("\"gubun\":\"0\"");
    }

    @Test
    @DisplayName("해외는 켜기 전에는 지원하지 않는 시장이고 제공자를 부르지 않는다")
    void overseasCanBeTurnedOff() {
        LsSecMarketDataAdapter adapter = adapter(false);
        assertThat(adapter.capabilities().supportedMarkets()).containsExactly("XKRX");
        assertThat(adapter.capabilities().mode()).isEqualTo(MarketDataMode.LIVE);
        PriceResult result = adapter.getPrices(
                refs(new InstrumentRef(UUID.randomUUID(), "82TSLA", "XNAS", "TSLA")), clock.instant(), LAST);
        assertThat(result.missing()).extracting(PriceResult.Missing::reason).containsExactly("UNSUPPORTED_MARKET");
        assertThat(requests).isEmpty();
    }

    @Test
    @DisplayName("해외(켰을 때): 나스닥 가격과 목록 쪽 넘김, 다른 거래소는 뺀다")
    void readsNasdaqWhenEnabled() {
        answer("g3101", ok("{\"rsp_cd\":\"00000\",\"g3101OutBlock\":{\"keysymbol\":\"82TSLA\",\"korname\":\"테슬라\","
                + "\"currency\":\"USD\",\"price\":401.123400}}"));
        answer("g3190",
                new Answer(200, """
                        {"rsp_cd":"00000","g3190OutBlock":{"cts_value":"next"},"g3190OutBlock1":[
                         {"keysymbol":"82TSLA","exchcd":"82","symbol":"TSLA","korname":"테슬라","currency":"USD","isin":"US88160R1014"},
                         {"keysymbol":"81KO","exchcd":"81","symbol":"KO","korname":"코카콜라","currency":"USD","isin":""}]}""",
                        Map.of("tr_cont", "Y", "tr_cont_key", "page-2")),
                ok("{\"rsp_cd\":\"00000\",\"g3190OutBlock\":{\"cts_value\":\"\"},\"g3190OutBlock1\":[]}"));
        LsSecMarketDataAdapter adapter = adapter(true);
        PriceResult prices = adapter.getPrices(
                refs(new InstrumentRef(UUID.randomUUID(), "82TSLA", "XNAS", "TSLA")), clock.instant(), LAST);
        assertThat(prices.items().getFirst().price()).isEqualByComparingTo("401.1234");
        assertThat(prices.items().getFirst().currency().getCurrencyCode()).isEqualTo("USD");

        InstrumentMasterPage first = adapter.listInstruments("XNAS", null);
        assertThat(first.items()).extracting(InstrumentMasterPage.Item::symbol).containsExactly("TSLA");
        InstrumentMasterPage second = adapter.listInstruments("XNAS", first.nextCursor());
        assertThat(second.nextCursor()).isNull();
        assertThat(calls("g3190").get(1).continuationKey()).isEqualTo("page-2");
        assertThat(calls("g3190").get(1).body()).contains("\"cts_value\":\"next\"");
        assertThat(calls("g3190")).allSatisfy(call -> assertThat(call.body()).contains("\"exgubun\":\"2\""));
    }

    @Test
    @DisplayName("일별 종가: 국내 t8410·미국 g3204를 수정주가 없이 묻고, 0원·구간 밖·날짜가 아닌 줄은 버린다 (ADR 0041)")
    void readsDailyCloses() {
        answer("t8410", ok("""
                {"rsp_cd":"00000","t8410OutBlock1":[
                 {"date":"20261228","open":69900,"high":70300,"low":69800,"close":70100},{"date":"20261229","close":"70500","open":0},
                 {"date":"20261230","close":0},{"date":"20251230","close":1},{"date":"","close":5}]}"""));
        answer("g3204", ok("""
                {"rsp_cd":"00000","g3204OutBlock1":[{"date":"20261229","close":61.25}]}"""));
        LsSecMarketDataAdapter adapter = adapter(true);
        java.time.LocalDate from = java.time.LocalDate.parse("2026-12-01");
        java.time.LocalDate to = java.time.LocalDate.parse("2026-12-30");

        assertThat(adapter.getDailyCloses(new InstrumentRef(UUID.randomUUID(), "005930", "XKRX", "005930"), from, to))
                .containsExactly(
                        new com.kharmine.common.domain.marketdata.DailyClose(
                                java.time.LocalDate.parse("2026-12-28"), new BigDecimal("69900"), new BigDecimal("70300"),
                                new BigDecimal("69800"), new BigDecimal("70100"), KRW),
                        // 0으로 온 시가는 없는 값이다.
                        com.kharmine.common.domain.marketdata.DailyClose.closeOnly(
                                java.time.LocalDate.parse("2026-12-29"), new BigDecimal("70500"), KRW));
        assertThat(calls("t8410").getFirst().body())
                .contains("\"shcode\":\"005930\"", "\"gubun\":\"2\"", "\"sujung\":\"N\"",
                        "\"sdate\":\"20261201\"", "\"edate\":\"20261230\"");

        assertThat(adapter.getDailyCloses(new InstrumentRef(UUID.randomUUID(), "81KO", "XNYS", "KO"), from, to))
                .extracting(com.kharmine.common.domain.marketdata.DailyClose::close)
                .containsExactly(new BigDecimal("61.25"));
        assertThat(calls("g3204").getFirst().body())
                .contains("\"keysymbol\":\"81KO\"", "\"exchcd\":\"81\"", "\"sujung\":\"N\"");

        // 지원하지 않는 시장과 해외를 끈 경우는 부르지 않는다.
        assertThat(adapter.getDailyCloses(new InstrumentRef(UUID.randomUUID(), "X", "XTKS", "X"), from, to)).isEmpty();
        assertThat(adapter(false).getDailyCloses(
                new InstrumentRef(UUID.randomUUID(), "82TSLA", "XNAS", "TSLA"), from, to)).isEmpty();
        assertThat(calls("g3204")).hasSize(1);
    }

    @Test
    @DisplayName("해외(켰을 때): 뉴욕·아멕스는 XNYS 하나로 묶고, 목록은 뉴욕 다음에 아멕스를 이어 읽는다 (ADR 0040)")
    void readsNewYorkAndAmexAsOneMarket() {
        answer("g3101", ok("{\"rsp_cd\":\"00000\",\"g3101OutBlock\":{\"keysymbol\":\"81KO\",\"korname\":\"코카콜라\","
                + "\"currency\":\"USD\",\"price\":60.5}}"));
        answer("g3190",
                ok("""
                        {"rsp_cd":"00000","g3190OutBlock":{"cts_value":""},"g3190OutBlock1":[
                         {"keysymbol":"81KO","exchcd":"81","symbol":"KO","korname":"코카콜라","currency":"USD","isin":"US1912161007"},
                         {"keysymbol":"82TSLA","exchcd":"82","symbol":"TSLA","korname":"테슬라","currency":"USD","isin":""}]}"""),
                ok("""
                        {"rsp_cd":"00000","g3190OutBlock":{"cts_value":""},"g3190OutBlock1":[
                         {"keysymbol":"81SPY","exchcd":"81","symbol":"SPY","korname":"SPDR S&P 500","currency":"USD","isin":""}]}"""));
        LsSecMarketDataAdapter adapter = adapter(true);
        assertThat(adapter.capabilities().supportedMarkets()).containsExactlyInAnyOrder("XKRX", "XNAS", "XNYS");

        PriceResult prices = adapter.getPrices(
                refs(new InstrumentRef(UUID.randomUUID(), "81KO", "XNYS", "KO")), clock.instant(), LAST);
        assertThat(prices.items().getFirst().price()).isEqualByComparingTo("60.5");
        assertThat(calls("g3101").getFirst().body()).contains("\"exchcd\":\"81\"");

        InstrumentMasterPage first = adapter.listInstruments("XNYS", null);
        assertThat(first.items()).extracting(InstrumentMasterPage.Item::mic, InstrumentMasterPage.Item::symbol)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("XNYS", "KO"));
        assertThat(first.nextCursor()).isNotNull();
        InstrumentMasterPage second = adapter.listInstruments("XNYS", first.nextCursor());
        assertThat(second.items()).extracting(InstrumentMasterPage.Item::symbol).containsExactly("SPY");
        assertThat(second.nextCursor()).isNull();
        assertThat(calls("g3190").get(0).body()).contains("\"exgubun\":\"1\"");
        assertThat(calls("g3190").get(1).body()).contains("\"exgubun\":\"3\"");
        assertThat(calls("g3190").get(1).continuationKey()).isNullOrEmpty();
    }
}
