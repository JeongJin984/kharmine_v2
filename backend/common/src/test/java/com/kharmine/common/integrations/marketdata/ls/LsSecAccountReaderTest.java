package com.kharmine.common.integrations.marketdata.ls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.accountimport.BrokerAccountReader.Balance;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Cash;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Credentials;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Holding;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Unsupported;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** LS 잔고 조회(가짜 서버). 요청·응답 모양은 공식 TR 명세의 t0424·COSOQ00201을 따른다. */
class LsSecAccountReaderTest {

    private static final Credentials KEYS = new Credentials("user-app-key", "user-app-secret");
    private static final String NO_OVERSEAS =
            "{\"rsp_cd\":\"00000\",\"COSOQ00201OutBlock2\":{\"RecCnt\":1},\"COSOQ00201OutBlock3\":[],\"COSOQ00201OutBlock4\":[]}";

    private record Answer(int status, String body, String nextKey) {
    }

    private record Request(String path, String tr, String nextKey, String body) {
    }

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Map<String, Deque<Answer>> answers = new HashMap<>();
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
        answer("token", new Answer(200, "{\"access_token\":\"t\",\"expires_in\":86400}", null));
        answer("COSOQ00201", new Answer(200, NO_OVERSEAS, null));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private synchronized void handle(HttpExchange exchange) throws IOException {
        String tr = exchange.getRequestHeaders().getFirst("tr_cd");
        requests.add(new Request(exchange.getRequestURI().getPath(), tr,
                exchange.getRequestHeaders().getFirst("tr_cont_key"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        Deque<Answer> queue = answers.get(tr == null ? "token" : tr);
        Answer answer = queue == null ? new Answer(500, "{}", null) : queue.size() > 1 ? queue.poll() : queue.peek();
        exchange.getResponseHeaders().add("tr_cont", answer.nextKey() == null ? "N" : "Y");
        if (answer.nextKey() != null) {
            exchange.getResponseHeaders().add("tr_cont_key", answer.nextKey());
        }
        byte[] bytes = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(answer.status(), bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private void answer(String tr, Answer... list) {
        answers.put(tr, new ArrayDeque<>(List.of(list)));
    }

    private static String row(String code, String quantity, String cost, String loan, String market, String kind) {
        return "{\"expcode\":\"" + code + "\",\"hname\":\"종목" + code + "\",\"janqty\":" + quantity + ",\"pamt\":" + cost
                + ",\"sinamt\":" + loan + ",\"marketgb\":\"" + market + "\",\"jonggb\":\"" + kind + "\"}";
    }

    private static String domestic(String cash, String next, String... rows) {
        return "{\"rsp_cd\":\"00000\",\"t0424OutBlock\":{\"sunamt1\":" + cash + ",\"cts_expcode\":\"" + next
                + "\"},\"t0424OutBlock1\":[" + String.join(",", rows) + "]}";
    }

    private Balance read() {
        return new LsSecAccountReader(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                Clock.fixed(Instant.parse("2026-12-28T16:00:00Z"), ZoneOffset.UTC), duration -> { }).read(KEYS);
    }

    @Test
    @DisplayName("AT-81 국내 잔고를 끝까지 이어 읽고, 신용·채권·0주를 구분한다")
    void readsEveryDomesticPage() {
        answer("t0424",
                new Answer(200, domestic("1500000", "NEXT", row("005930", "10", "70000", "0", "1", "3"),
                        row("A000660", "3", "\"150000.5\"", "0", "1", "3")), "k2"),
                new Answer(200, domestic("999", "", row("035720", "5", "40000", "100000", "1", "3"),
                        row("KR1035017", "100", "9900", "0", "2", " "), row("051910", "0", "1", "0", "1", "3")), null));

        Balance balance = read();

        assertThat(balance.holdings()).extracting(Holding::symbol, Holding::unsupported).containsExactly(
                org.assertj.core.groups.Tuple.tuple("005930", null),
                org.assertj.core.groups.Tuple.tuple("000660", null),
                org.assertj.core.groups.Tuple.tuple("035720", Unsupported.CREDIT),
                org.assertj.core.groups.Tuple.tuple("KR1035017", Unsupported.NOT_A_STOCK));
        assertThat(balance.holdings().get(1).averageCost()).isEqualByComparingTo("150000.5");
        assertThat(balance.cash()).containsExactly(new Cash("KRW", new BigDecimal("1500000")));
        assertThat(balance.overseasRead()).isTrue();
        List<Request> pages = requests.stream().filter(request -> "t0424".equals(request.tr())).toList();
        assertThat(pages).hasSize(2);
        assertThat(pages.get(1).nextKey()).isEqualTo("k2");
        assertThat(pages.get(1).body()).contains("\"cts_expcode\":\"NEXT\"");
    }

    @Test
    @DisplayName("AT-81 해외 잔고: 한국 날짜로 부르고, 일반·소수점 줄을 수량 가중 평균으로 합친다")
    void readsOverseasBalance() {
        answer("t0424", new Answer(200, domestic("0", ""), null));
        answer("COSOQ00201", new Answer(200, """
                {"rsp_cd":"00000","COSOQ00201OutBlock2":{"RecCnt":1},
                 "COSOQ00201OutBlock3":[{"CrcyCode":"USD","FcurrDps":"120.5000"}],
                 "COSOQ00201OutBlock4":[
                  {"CrcyCode":"USD","ShtnIsuNo":"TSLA","JpnMktHanglIsuNm":"테슬라","AstkBalQty":"3","FcstckUprc":"200","LoanAmt":0,"FcurrMktCode":"82"},
                  {"CrcyCode":"USD","ShtnIsuNo":"TSLA","JpnMktHanglIsuNm":"테슬라","AstkBalQty":"1","FcstckUprc":"300","LoanAmt":0,"FcurrMktCode":"82"},
                  {"CrcyCode":"USD","ShtnIsuNo":"KO","JpnMktHanglIsuNm":"코카콜라","AstkBalQty":"2","FcstckUprc":"60","LoanAmt":0,"FcurrMktCode":"81"},
                  {"CrcyCode":"USD","ShtnIsuNo":"ZZZ","JpnMktHanglIsuNm":"모름","AstkBalQty":"1","FcstckUprc":"1","LoanAmt":0}]}
                """, null));

        Balance balance = read();

        assertThat(balance.holdings()).extracting(Holding::market, Holding::symbol).containsExactly(
                org.assertj.core.groups.Tuple.tuple("XNAS", "TSLA"),
                org.assertj.core.groups.Tuple.tuple("XNYS", "KO"),
                org.assertj.core.groups.Tuple.tuple("", "ZZZ"));
        assertThat(balance.holdings().getFirst()).satisfies(holding -> {
            assertThat(holding.quantity()).isEqualByComparingTo("4");
            assertThat(holding.averageCost()).isEqualByComparingTo("225");
        });
        assertThat(balance.cash()).containsExactly(new Cash("USD", new BigDecimal("120.5000")));
        assertThat(requests).filteredOn(request -> "COSOQ00201".equals(request.tr())).singleElement()
                .satisfies(request -> assertThat(request.body())
                        .contains("COSOQ00201InBlock1").contains("\"BaseDt\":\"20261229\""));
    }

    @Test
    @DisplayName("AT-81 해외 조회가 실패하면 국내만 돌려주고, 읽지 못했다고 알린다")
    void overseasFailureIsReported() {
        answer("t0424", new Answer(200, domestic("1000", "", row("005930", "1", "1", "0", "1", "3")), null));
        answer("COSOQ00201", new Answer(500, "{\"rsp_cd\":\"01234\"}", null));
        Balance balance = read();
        assertThat(balance.holdings()).hasSize(1);
        assertThat(balance.overseasRead()).isFalse();
    }

    @Test
    @DisplayName("AT-81 숫자가 아닌 수량이나 끝나지 않는 연속 조회는 성공으로 보지 않는다")
    void brokenAnswersFail() {
        answer("t0424", new Answer(200, domestic("1000", "", row("005930", "\"-\"", "1", "0", "1", "3")), null));
        assertThatThrownBy(this::read).isInstanceOf(MarketDataException.class);
        answer("t0424", new Answer(200, domestic("1000", "X", row("005930", "1", "1", "0", "1", "3")), "again"));
        assertThatThrownBy(this::read).isInstanceOf(MarketDataException.class);
    }

    @Test
    @DisplayName("AT-82 거부된 키: 오류에 키가 없고, 조회 TR만 부른다")
    void refusedKeyDoesNotLeak() {
        answer("token", new Answer(403, "{\"error_code\":\"IGW00103\"}", null));
        assertThatThrownBy(this::read)
                .isInstanceOfSatisfying(MarketDataException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.AUTH_FAILED))
                .hasMessageNotContaining("user-app");
        assertThat(KEYS.toString()).doesNotContain("user-app");

        answer("token", new Answer(200, "{\"access_token\":\"t\",\"expires_in\":86400}", null));
        answer("t0424", new Answer(200, domestic("1", ""), null));
        requests.clear();
        read();
        assertThat(requests).extracting(Request::path).allMatch(Set.of(
                "/oauth2/token", "/stock/accno", "/overseas-stock/accno")::contains);
    }

    @Test
    @DisplayName("AT-82 운영자 키로는 잔고를, 사용자 키로는 시세를 부를 수 없다")
    void eachKeyHasItsOwnCalls() {
        URI url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        LsSecClient operator = new LsSecClient(
                url, "k", "s", LsSecClient.MARKET_DATA_TRS, Clock.systemUTC(), duration -> { });
        assertThatThrownBy(() -> operator.call(LsSecClient.Tr.DOMESTIC_BALANCE, Map.of(), null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(requests).isEmpty();
    }
}
