package com.kharmine.common.integrations.marketdata.ls;

import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import com.kharmine.common.domain.marketdata.DailyClose;
import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities.RateLimitPolicy;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PricePolicy;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import com.kharmine.common.integrations.marketdata.ls.LsSecClient.Reply;
import com.kharmine.common.integrations.marketdata.ls.LsSecClient.Tr;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * LS증권 시세 ({@code LS_SEC}, ARCH 8.1). 운영자 키로 현재가·종목 목록·환율만 받는다.
 * 요청에는 종목 코드만 들어간다(INV-11).
 *
 * <ul>
 *   <li>국내: t1102(KRX 현재가), t8436(종목 목록).</li>
 *   <li>환율: t3521. 원/달러는 그대로, 엔·유로·위안은 달러를 거쳐 계산한다.</li>
 *   <li>해외(나스닥, 뉴욕·아멕스): g3101, g3190. {@code overseasEnabled}가 false면 받지 않는다.
 *       뉴욕·아멕스는 LS가 한 거래소 코드(81)로 주므로 운영 MIC {@code XNYS} 하나로 묶는다(ADR 0040).</li>
 * </ul>
 */
public class LsSecMarketDataAdapter implements MarketDataAdapter {

    public static final String PROVIDER_CODE = "LS_SEC";
    public static final URI BASE_URL = URI.create("https://openapi.ls-sec.co.kr:8080");

    private static final String KRX = "XKRX";
    /**
     * 해외 시장. {@code masterSegments}는 g3190의 거래소구분이다. 공식 명세에 값 설명이 없어 실제 응답으로 확인했고
     * (1 뉴욕, 2 나스닥, 3 아멕스, 2026-12-30), 응답의 거래소코드로 다시 거른다.
     */
    private record UsMarket(String mic, String exchangeCode, List<String> masterSegments) {
    }

    private static final UsMarket NASDAQ = new UsMarket("XNAS", "82", List.of("2"));
    private static final UsMarket NYSE = new UsMarket("XNYS", "81", List.of("1", "3"));
    private static final Map<String, UsMarket> US_MARKETS = Map.of(NASDAQ.mic(), NASDAQ, NYSE.mic(), NYSE);
    private static final int MASTER_PAGE_SIZE = 500;
    private static final int DAILY_ROWS = 500;
    private static final Currency KRW = Currency.getInstance("KRW");
    private static final Currency USD = Currency.getInstance("USD");
    /**
     * 1 통화 = ? 원을 그대로 주는 심벌만 쓴다(역수·교차 계산 금지, SPEC 9장). 엔은 1엔 기준이다(2026-12-28 실제 응답으로 확인).
     * 유로(EURKRWCOMP)는 고시일이 비어 있어 넣지 않았다(ADR 0017).
     */
    private static final Map<String, String> WON_RATES =
            Map.of("USD", "USDKRWSMBS", "JPY", "JPYKRWCOMP", "CNY", "CNYKRWCOMP");
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final LsSecClient client;
    private final Clock clock;
    private final boolean overseasEnabled;

    public LsSecMarketDataAdapter(
            URI baseUrl, String appKey, String appSecret, boolean overseasEnabled, Clock clock, Sleeper sleeper) {
        this.client = new LsSecClient(
                baseUrl, appKey, appSecret, LsSecClient.MARKET_DATA_TRS, clock, sleeper);
        this.clock = clock;
        this.overseasEnabled = overseasEnabled;
    }

    @Override
    public MarketDataCapabilities capabilities() {
        return new MarketDataCapabilities(
                PROVIDER_CODE, MarketDataMode.LIVE, overseasEnabled ? Set.of(KRX, NASDAQ.mic(), NYSE.mic()) : Set.of(KRX), true,
                Set.of(PriceType.LAST), new RateLimitPolicy(10));
    }

    /**
     * 한 종목의 일시 장애는 {@link PriceResult#TEMPORARY_FAILURE}로 돌려주고 나머지를 계속 받는다.
     * 하나도 받지 못했을 때만 예외다. 한도 초과·응답 없음이면 남은 종목은 부르지 않는다.
     */
    @Override
    public PriceResult getPrices(Set<InstrumentRef> instruments, Instant valuationAt, PricePolicy policy) {
        List<PriceResult.Item> items = new ArrayList<>();
        List<PriceResult.Missing> missing = new ArrayList<>();
        boolean answered = false;
        MarketDataException failure = null;
        for (InstrumentRef ref : instruments) {
            if (failure != null && failure.kind() != Kind.SERVER_ERROR) {
                missing.add(new PriceResult.Missing(ref.instrumentId(), PriceResult.TEMPORARY_FAILURE));
                continue;
            }
            try {
                price(ref, items, missing);
                answered = true;
            } catch (MarketDataException e) {
                if (e.kind() == Kind.AUTH_FAILED) {
                    throw e;
                }
                failure = e;
                missing.add(new PriceResult.Missing(ref.instrumentId(), PriceResult.TEMPORARY_FAILURE));
            }
        }
        if (failure != null && !answered) {
            throw failure;
        }
        return new PriceResult(items, missing, List.of());
    }

    private void price(InstrumentRef ref, List<PriceResult.Item> items, List<PriceResult.Missing> missing) {
        JsonNode out;
        Currency currency;
        String nameField;
        if (KRX.equals(ref.mic())) {
            out = client.call(Tr.DOMESTIC_PRICE, Map.of("shcode", ref.providerInstrumentId(), "exchgubun", "K"), null)
                    .body().path("t1102OutBlock");
            currency = KRW;
            nameField = "hname";
        } else if (US_MARKETS.containsKey(ref.mic()) && overseasEnabled) {
            out = client.call(Tr.OVERSEAS_PRICE, Map.of(
                            "delaygb", "R", "keysymbol", ref.providerInstrumentId(),
                            "exchcd", US_MARKETS.get(ref.mic()).exchangeCode(),
                            "symbol", ref.symbol()), null)
                    .body().path("g3101OutBlock");
            currency = USD;
            nameField = "korname";
        } else {
            missing.add(new PriceResult.Missing(ref.instrumentId(), "UNSUPPORTED_MARKET"));
            return;
        }
        BigDecimal price = decimal(out.path("price"));
        String answeredCode = text(out, KRX.equals(ref.mic()) ? "shcode" : "keysymbol");
        String answeredCurrency = text(out, "currency");
        if (out.isObject() && text(out, nameField).isEmpty() && answeredCode.isEmpty()) {
            missing.add(new PriceResult.Missing(ref.instrumentId(), "UNKNOWN_INSTRUMENT"));
        } else if (price == null || price.signum() <= 0
                || !answeredCode.isEmpty() && !answeredCode.equals(ref.providerInstrumentId())
                || !answeredCurrency.isEmpty() && !answeredCurrency.equals(currency.getCurrencyCode())) {
            // 0원이나 다른 종목·통화의 값을 가격으로 쓰지 않는다.
            missing.add(new PriceResult.Missing(ref.instrumentId(), "NO_PRICE"));
        } else {
            // 두 TR 모두 가격의 시각을 주지 않는다. 받은 시각이 "제공자가 현재가라고 답한 시각"이다(ADR 0017).
            items.add(new PriceResult.Item(ref.instrumentId(), price, currency, PriceType.LAST, clock.instant()));
        }
    }

    @Override
    public FxResult getFxRates(Set<Currency> quoteCurrencies, Currency base, Instant valuationAt) {
        List<FxResult.Item> items = new ArrayList<>();
        List<FxResult.Missing> missing = new ArrayList<>();
        for (Currency quote : quoteCurrencies) {
            String symbol = KRW.equals(base) ? WON_RATES.get(quote.getCurrencyCode()) : null;
            FxResult.Item rate = symbol == null ? null : wonRate(quote, symbol);
            if (rate == null) {
                missing.add(new FxResult.Missing(quote, "NO_RATE"));
            } else {
                items.add(rate);
            }
        }
        return new FxResult(items, missing);
    }

    private FxResult.Item wonRate(Currency quote, String symbol) {
        JsonNode out = client.call(Tr.EXCHANGE_RATE, Map.of("kind", "R", "symbol", symbol), null)
                .body().path("t3521OutBlock");
        BigDecimal value = decimal(out.path("close"));
        Instant asOf = rateAsOf(text(out, "date"));
        // 고시일이 없는 값은 언제 것인지 알 수 없으므로 쓰지 않는다.
        boolean usable = value != null && value.signum() > 0 && asOf != null && symbol.equals(text(out, "symbol"));
        return usable ? new FxResult.Item(quote, value, asOf) : null;
    }

    /** 환율은 고시일만 온다. 오늘 것이면 받은 시각, 지난 것이면 그날의 끝(KST)이다. 휴일 환율을 새것처럼 보이지 않게 한다. */
    private Instant rateAsOf(String date) {
        try {
            Instant now = clock.instant();
            Instant endOfDay = LocalDate.parse(date, DateTimeFormatter.BASIC_ISO_DATE).plusDays(1).atStartOfDay(KST)
                    .toInstant().minusSeconds(1);
            return endOfDay.isAfter(now) ? now : endOfDay;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    @Override
    public InstrumentMasterPage listInstruments(String market, String pageCursor) {
        if (KRX.equals(market)) {
            return domesticMaster();
        }
        if (US_MARKETS.containsKey(market) && overseasEnabled) {
            return overseasMaster(US_MARKETS.get(market), pageCursor);
        }
        return new InstrumentMasterPage(List.of(), null);
    }

    /** t8436은 코스피·코스닥 전 종목을 한 번에 준다. */
    private InstrumentMasterPage domesticMaster() {
        JsonNode rows = client.call(Tr.DOMESTIC_MASTER, Map.of("gubun", "0"), null).body().path("t8436OutBlock");
        List<InstrumentMasterPage.Item> items = new ArrayList<>();
        for (JsonNode row : rows) {
            String code = text(row, "shcode");
            String name = text(row, "hname");
            if (code.isEmpty() || name.isEmpty()) {
                continue;
            }
            String assetType = switch (text(row, "etfgubun")) {
                case "1" -> "ETF";
                case "2" -> "ETN";
                default -> "STOCK";
            };
            items.add(new InstrumentMasterPage.Item(
                    code, KRX, code, name, KRW, assetType, isin(text(row, "expcode"))));
        }
        return new InstrumentMasterPage(items, null);
    }

    /** 커서 = 거래소구분 순번 + 줄바꿈 + 연속키 + 줄바꿈 + 연속구분(cts_value). 한 거래소구분을 다 읽으면 다음으로 넘어간다. */
    private InstrumentMasterPage overseasMaster(UsMarket market, String cursor) {
        String[] parts = cursor == null ? new String[] {"0", "", ""} : cursor.split("\n", 3);
        int segment;
        try {
            segment = Integer.parseInt(parts[0]);
        } catch (NumberFormatException e) {
            segment = -1;
        }
        if (parts.length != 3 || segment < 0 || segment >= market.masterSegments().size()) {
            throw new IllegalArgumentException("unknown instrument master cursor");
        }
        String continuationKey = parts[1].isEmpty() ? null : parts[1];
        String position = parts[2];
        Reply reply = client.call(Tr.OVERSEAS_MASTER, Map.of(
                "delaygb", "R", "natcode", "US", "exgubun", market.masterSegments().get(segment),
                "readcnt", MASTER_PAGE_SIZE, "cts_value", position), continuationKey);
        List<InstrumentMasterPage.Item> items = new ArrayList<>();
        for (JsonNode row : reply.body().path("g3190OutBlock1")) {
            String symbol = text(row, "symbol");
            String keySymbol = text(row, "keysymbol");
            String name = text(row, "korname").isEmpty() ? text(row, "engname") : text(row, "korname");
            if (symbol.isEmpty() || keySymbol.isEmpty() || name.isEmpty() || !market.exchangeCode().equals(text(row, "exchcd"))
                    || !USD.getCurrencyCode().equals(text(row, "currency"))) {
                continue;
            }
            // 이 TR은 주식과 ETF를 구분해 주지 않는다. 모르는 것을 지어내지 않고 STOCK으로 둔다.
            items.add(new InstrumentMasterPage.Item(
                    keySymbol, market.mic(), symbol, name, USD, "STOCK", isin(text(row, "isin"))));
        }
        String next = text(reply.body().path("g3190OutBlock"), "cts_value");
        String nextCursor = null;
        if (reply.continuationKey() != null && !next.isEmpty() && !next.equals(position)) {
            nextCursor = segment + "\n" + reply.continuationKey() + "\n" + next;
        } else if (segment + 1 < market.masterSegments().size()) {
            nextCursor = (segment + 1) + "\n\n";
        }
        return new InstrumentMasterPage(items, nextCursor);
    }

    /**
     * 일별 종가: 국내 t8410, 미국 g3204. 한 번에 500일까지 온다(이어 받지 않는다). 수정주가를 쓰지 않는다:
     * 원장의 수량이 그날 기준이기 때문이다.
     */
    @Override
    public List<DailyClose> getDailyCloses(InstrumentRef ref, LocalDate from, LocalDate to) {
        String start = from.format(DateTimeFormatter.BASIC_ISO_DATE);
        String end = to.format(DateTimeFormatter.BASIC_ISO_DATE);
        JsonNode rows;
        Currency currency;
        if (KRX.equals(ref.mic())) {
            rows = client.call(Tr.DOMESTIC_DAILY, Map.of(
                            "shcode", ref.providerInstrumentId(), "gubun", "2", "qrycnt", DAILY_ROWS, "sdate", start,
                            "edate", end, "cts_date", "", "comp_yn", "N", "sujung", "N"), null)
                    .body().path("t8410OutBlock1");
            currency = KRW;
        } else if (US_MARKETS.containsKey(ref.mic()) && overseasEnabled) {
            rows = client.call(Tr.OVERSEAS_DAILY, Map.ofEntries(
                            Map.entry("sujung", "N"), Map.entry("delaygb", "R"),
                            Map.entry("keysymbol", ref.providerInstrumentId()),
                            Map.entry("exchcd", US_MARKETS.get(ref.mic()).exchangeCode()),
                            Map.entry("symbol", ref.symbol()), Map.entry("gubun", "2"),
                            Map.entry("qrycnt", DAILY_ROWS), Map.entry("comp_yn", "N"), Map.entry("sdate", start),
                            Map.entry("edate", end), Map.entry("cts_date", ""), Map.entry("cts_info", "")), null)
                    .body().path("g3204OutBlock1");
            currency = USD;
        } else {
            return List.of();
        }
        List<DailyClose> closes = new ArrayList<>();
        for (JsonNode row : rows) {
            BigDecimal close = decimal(row.path("close"));
            LocalDate date;
            try {
                date = LocalDate.parse(text(row, "date"), DateTimeFormatter.BASIC_ISO_DATE);
            } catch (DateTimeParseException e) {
                continue;
            }
            // 0원이나 구간 밖의 줄은 종가로 쓰지 않는다.
            if (close != null && close.signum() > 0 && !date.isBefore(from) && !date.isAfter(to)) {
                closes.add(new DailyClose(
                        date, positive(row.path("open")), positive(row.path("high")), positive(row.path("low")), close,
                        currency));
            }
        }
        return closes;
    }

    /** 0이나 숫자가 아닌 값은 없는 것으로 본다. */
    private static BigDecimal positive(JsonNode node) {
        BigDecimal value = decimal(node);
        return value != null && value.signum() > 0 ? value : null;
    }

    private static String isin(String value) {
        return value.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]") ? value : null;
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).asString("").strip();
    }

    /** 명세는 Number지만 문자열로 와도 읽는다. 숫자가 아니면 null. */
    private static BigDecimal decimal(JsonNode node) {
        if (node.isNumber()) {
            return node.decimalValue();
        }
        String value = node.asString("").strip();
        return value.matches("-?\\d{1,18}(\\.\\d{1,12})?") ? new BigDecimal(value) : null;
    }
}
