package com.kharmine.common.integrations.marketdata.ls;

import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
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
import com.kharmine.common.domain.numeric.DecimalPolicy;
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
import java.util.HashMap;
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
 *   <li>해외(나스닥): g3101, g3190. 실제 키로 확인하기 전에는 꺼 둔다({@code overseasEnabled}).</li>
 * </ul>
 */
public class LsSecMarketDataAdapter implements MarketDataAdapter {

    public static final String PROVIDER_CODE = "LS_SEC";
    public static final URI BASE_URL = URI.create("https://openapi.ls-sec.co.kr:8080");

    private static final String KRX = "XKRX";
    private static final String NASDAQ = "XNAS";
    private static final String LS_NASDAQ = "82";
    /** g3190의 거래소구분. 공식 명세에 값 설명이 없어 응답의 거래소코드로 다시 거른다. */
    private static final String LS_NASDAQ_MASTER_SEGMENT = "2";
    private static final int MASTER_PAGE_SIZE = 500;
    private static final Currency KRW = Currency.getInstance("KRW");
    private static final Currency USD = Currency.getInstance("USD");
    private static final String USD_KRW = "USDKRWSMBS";
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final LsSecClient client;
    private final Clock clock;
    private final boolean overseasEnabled;

    public LsSecMarketDataAdapter(
            URI baseUrl, String appKey, String appSecret, boolean overseasEnabled, Clock clock, Sleeper sleeper) {
        this.client = new LsSecClient(baseUrl, appKey, appSecret, clock, sleeper);
        this.clock = clock;
        this.overseasEnabled = overseasEnabled;
    }

    @Override
    public MarketDataCapabilities capabilities() {
        return new MarketDataCapabilities(
                PROVIDER_CODE, MarketDataMode.LIVE, overseasEnabled ? Set.of(KRX, NASDAQ) : Set.of(KRX), true,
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
        } else if (NASDAQ.equals(ref.mic()) && overseasEnabled) {
            out = client.call(Tr.OVERSEAS_PRICE, Map.of(
                            "delaygb", "R", "keysymbol", ref.providerInstrumentId(), "exchcd", LS_NASDAQ,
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

    private record Rate(BigDecimal value, Instant asOf) {
    }

    @Override
    public FxResult getFxRates(Set<Currency> quoteCurrencies, Currency base, Instant valuationAt) {
        List<FxResult.Item> items = new ArrayList<>();
        List<FxResult.Missing> missing = new ArrayList<>();
        Map<String, Rate> received = new HashMap<>();
        for (Currency quote : quoteCurrencies) {
            Rate rate = KRW.equals(base) ? rate(quote, received) : null;
            if (rate == null) {
                missing.add(new FxResult.Missing(quote, "NO_RATE"));
            } else {
                items.add(new FxResult.Item(quote, rate.value(), rate.asOf()));
            }
        }
        return new FxResult(items, missing);
    }

    /** 1 quote = ? KRW. 모르는 통화는 null. 엔은 100엔 단위 표시와 헷갈리지 않게 달러를 거쳐 1엔 값으로 만든다. */
    private Rate rate(Currency quote, Map<String, Rate> received) {
        return switch (quote.getCurrencyCode()) {
            case "USD" -> pair(USD_KRW, received);
            case "JPY" -> cross(pair(USD_KRW, received), pair("USDJPYCOMP", received), true);
            case "CNY" -> cross(pair(USD_KRW, received), pair("USDCNYCOMP", received), true);
            case "EUR" -> cross(pair(USD_KRW, received), pair("EURUSDCOMP", received), false);
            default -> null;
        };
    }

    private static Rate cross(Rate usdKrw, Rate other, boolean perDollar) {
        if (usdKrw == null || other == null) {
            return null;
        }
        BigDecimal value = perDollar
                ? DecimalPolicy.divide(usdKrw.value(), other.value())
                : usdKrw.value().multiply(other.value());
        return new Rate(value, usdKrw.asOf().isBefore(other.asOf()) ? usdKrw.asOf() : other.asOf());
    }

    private Rate pair(String symbol, Map<String, Rate> received) {
        if (received.containsKey(symbol)) {
            return received.get(symbol);
        }
        JsonNode out = client.call(Tr.EXCHANGE_RATE, Map.of("kind", "R", "symbol", symbol), null)
                .body().path("t3521OutBlock");
        BigDecimal value = decimal(out.path("close"));
        Instant asOf = rateAsOf(text(out, "date"));
        boolean usable = value != null && value.signum() > 0 && asOf != null && symbol.equals(text(out, "symbol"));
        Rate rate = usable ? new Rate(value, asOf) : null;
        received.put(symbol, rate);
        return rate;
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
        if (NASDAQ.equals(market) && overseasEnabled) {
            return overseasMaster(pageCursor);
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

    /** 커서 = 연속키 + 줄바꿈 + 연속구분(cts_value). */
    private InstrumentMasterPage overseasMaster(String cursor) {
        String[] parts = cursor == null ? new String[] {null, ""} : cursor.split("\n", 2);
        Reply reply = client.call(Tr.OVERSEAS_MASTER, Map.of(
                "delaygb", "R", "natcode", "US", "exgubun", LS_NASDAQ_MASTER_SEGMENT, "readcnt", MASTER_PAGE_SIZE,
                "cts_value", parts[1]), parts[0]);
        List<InstrumentMasterPage.Item> items = new ArrayList<>();
        for (JsonNode row : reply.body().path("g3190OutBlock1")) {
            String symbol = text(row, "symbol");
            String keySymbol = text(row, "keysymbol");
            String name = text(row, "korname").isEmpty() ? text(row, "engname") : text(row, "korname");
            if (symbol.isEmpty() || keySymbol.isEmpty() || name.isEmpty() || !LS_NASDAQ.equals(text(row, "exchcd"))
                    || !USD.getCurrencyCode().equals(text(row, "currency"))) {
                continue;
            }
            // 이 TR은 주식과 ETF를 구분해 주지 않는다. 모르는 것을 지어내지 않고 STOCK으로 둔다.
            items.add(new InstrumentMasterPage.Item(
                    keySymbol, NASDAQ, symbol, name, USD, "STOCK", isin(text(row, "isin"))));
        }
        String next = text(reply.body().path("g3190OutBlock"), "cts_value");
        boolean more = reply.continuationKey() != null && !next.isEmpty() && !next.equals(parts[1]);
        return new InstrumentMasterPage(items, more ? reply.continuationKey() + "\n" + next : null);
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
