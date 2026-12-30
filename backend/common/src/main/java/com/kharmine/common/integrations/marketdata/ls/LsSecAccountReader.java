package com.kharmine.common.integrations.marketdata.ls;

import com.kharmine.common.application.accountimport.BrokerAccountReader;
import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import com.kharmine.common.integrations.marketdata.ls.LsSecClient.Reply;
import com.kharmine.common.integrations.marketdata.ls.LsSecClient.Tr;
import java.math.BigDecimal;
import java.math.MathContext;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * LS증권 잔고 조회 (ARCH 8.2, ADR 0020): 국내 t0424(잔고와 D+2 추정 예수금), 해외 COSOQ00201.
 *
 * <p>요청마다 새 클라이언트를 만들고 끝나면 버린다. 키와 토큰은 이 메서드 밖에 남지 않는다.
 * 응답의 계좌번호·계좌명·비밀번호 항목은 읽지 않는다.
 */
public class LsSecAccountReader implements BrokerAccountReader {

    private static final int MAX_PAGES = 20;
    private static final Pattern DOMESTIC_CODE = Pattern.compile("A?([0-9A-Z]{6})");
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** COSOQ00201의 외화시장코드. 뉴욕·아멕스는 한 코드로 온다(ADR 0040). */
    private static final Map<String, String> OVERSEAS_MARKETS = Map.of("81", "XNYS", "82", "XNAS");

    private final URI baseUrl;
    private final Clock clock;
    private final Sleeper sleeper;

    public LsSecAccountReader(URI baseUrl, Clock clock, Sleeper sleeper) {
        this.baseUrl = baseUrl;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    @Override
    public Balance read(Credentials credentials) {
        LsSecClient client = new LsSecClient(
                baseUrl, credentials.appKey(), credentials.appSecret(), LsSecClient.ACCOUNT_TRS, clock, sleeper);
        List<Holding> holdings = new ArrayList<>();
        Map<String, BigDecimal> cash = new LinkedHashMap<>();
        domestic(client, holdings, cash);
        boolean overseas = overseas(client, holdings, cash);
        List<Cash> balances = cash.entrySet().stream()
                .filter(entry -> entry.getValue().signum() != 0)
                .map(entry -> new Cash(entry.getKey(), entry.getValue()))
                .toList();
        return new Balance(merge(holdings), balances, overseas);
    }

    private static void domestic(LsSecClient client, List<Holding> holdings, Map<String, BigDecimal> cash) {
        String key = null;
        String nextCode = "";
        for (int page = 0; page < MAX_PAGES; page++) {
            Reply reply = client.call(Tr.DOMESTIC_BALANCE, Map.of(
                    "prcgb", "1", "chegb", "2", "dangb", "0", "charge", "0", "cts_expcode", nextCode), key);
            JsonNode summary = reply.body().path("t0424OutBlock");
            if (!summary.isObject()) {
                throw new MarketDataException(Kind.SERVER_ERROR, 0);
            }
            if (page == 0) {
                cash.put("KRW", required(summary.path("sunamt1")));
            }
            for (JsonNode row : rows(reply.body().path("t0424OutBlock1"))) {
                BigDecimal quantity = required(row.path("janqty"));
                if (quantity.signum() <= 0) {
                    continue;
                }
                Matcher code = DOMESTIC_CODE.matcher(text(row, "expcode"));
                boolean stock = code.matches() && !"2".equals(text(row, "marketgb"))
                        && !"9".equals(text(row, "jonggb"));
                holdings.add(new Holding(
                        "XKRX", code.matches() ? code.group(1) : text(row, "expcode"), text(row, "hname"), "KRW",
                        quantity, positive(row.path("pamt")),
                        positive(row.path("sinamt")) != null ? Unsupported.CREDIT
                                : stock ? null : Unsupported.NOT_A_STOCK));
            }
            if (reply.continuationKey() == null) {
                return;
            }
            key = reply.continuationKey();
            nextCode = text(summary, "cts_expcode");
        }
        // 일부만 읽은 잔고를 전체인 것처럼 돌려주지 않는다.
        throw new MarketDataException(Kind.SERVER_ERROR, 0);
    }

    /** 해외 거래를 신청하지 않은 계좌일 수 있어, 실패해도 국내 결과는 살리고 읽지 못했다고 알린다. */
    private boolean overseas(LsSecClient client, List<Holding> holdings, Map<String, BigDecimal> cash) {
        List<Holding> found = new ArrayList<>();
        Map<String, BigDecimal> deposits = new LinkedHashMap<>();
        String today = LocalDate.now(clock.withZone(KST)).format(DateTimeFormatter.BASIC_ISO_DATE);
        try {
            String key = null;
            for (int page = 0; page < MAX_PAGES; page++) {
                Reply reply = client.call(Tr.OVERSEAS_BALANCE, Map.of(
                        "RecCnt", 1, "BaseDt", today, "CrcyCode", "ALL", "AstkBalTpCode", "00"), key);
                if (reply.body().path("COSOQ00201OutBlock2").isMissingNode()) {
                    return false;
                }
                for (JsonNode row : rows(reply.body().path("COSOQ00201OutBlock3"))) {
                    String currency = text(row, "CrcyCode");
                    if (currency.matches("[A-Z]{3}") && !"KRW".equals(currency)) {
                        deposits.putIfAbsent(currency, required(row.path("FcurrDps")));
                    }
                }
                for (JsonNode row : rows(reply.body().path("COSOQ00201OutBlock4"))) {
                    BigDecimal quantity = required(row.path("AstkBalQty"));
                    if (quantity.signum() > 0) {
                        // 지원하는 해외 시장은 미국뿐이다. 다른 시장 종목은 종목 목록에 없어 걸러진다.
                        found.add(new Holding(
                                OVERSEAS_MARKETS.getOrDefault(text(row, "FcurrMktCode"), ""), text(row, "ShtnIsuNo"), text(row, "JpnMktHanglIsuNm"), text(row, "CrcyCode"),
                                quantity, positive(row.path("FcstckUprc")),
                                positive(row.path("LoanAmt")) != null ? Unsupported.CREDIT : null));
                    }
                }
                if (reply.continuationKey() == null) {
                    holdings.addAll(found);
                    cash.putAll(deposits);
                    return true;
                }
                key = reply.continuationKey();
            }
            return false;
        } catch (MarketDataException e) {
            return false;
        }
    }

    /** 같은 종목이 여러 줄(일반·소수점 등)로 오면 합친다. 평균 단가는 수량으로 가중하고, 하나라도 모르면 비운다. */
    private static List<Holding> merge(List<Holding> rows) {
        Map<String, Holding> merged = new LinkedHashMap<>();
        for (Holding row : rows) {
            merged.merge(row.market() + ":" + row.symbol() + ":" + row.unsupported(), row, (a, b) -> {
                BigDecimal quantity = a.quantity().add(b.quantity());
                BigDecimal cost = a.averageCost() == null || b.averageCost() == null ? null
                        : a.quantity().multiply(a.averageCost()).add(b.quantity().multiply(b.averageCost()))
                                .divide(quantity, MathContext.DECIMAL64);
                return new Holding(
                        a.market(), a.symbol(), a.name(), a.currency(), quantity, cost, a.unsupported());
            });
        }
        return List.copyOf(merged.values());
    }

    /** 명세에 Object로 적힌 반복 블록도 배열로 올 수 있어 둘 다 읽는다. */
    private static List<JsonNode> rows(JsonNode block) {
        List<JsonNode> rows = new ArrayList<>();
        if (block.isArray()) {
            block.forEach(rows::add);
        } else if (block.isObject()) {
            rows.add(block);
        }
        return rows;
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asString("").strip();
    }

    /** 숫자가 아니면 0으로 보지 않고 실패로 본다. */
    private static BigDecimal required(JsonNode node) {
        BigDecimal value = number(node);
        if (value == null) {
            throw new MarketDataException(Kind.SERVER_ERROR, 0);
        }
        return value;
    }

    private static BigDecimal positive(JsonNode node) {
        BigDecimal value = number(node);
        return value != null && value.signum() > 0 ? value : null;
    }

    private static BigDecimal number(JsonNode node) {
        if (node.isNumber()) {
            return node.decimalValue();
        }
        String value = node.asString("").strip();
        return value.matches("-?\\d{1,20}(\\.\\d{1,10})?") ? new BigDecimal(value) : null;
    }
}
