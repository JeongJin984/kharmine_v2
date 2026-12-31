package com.kharmine.common.integrations.marketdata.mock;

import com.kharmine.common.domain.marketdata.DailyClose;
import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities.RateLimitPolicy;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PricePolicy;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 모의 시세 제공자 ({@code MOCK}, ARCH 8장). fixture의 가격·환율을 그대로 돌려주므로 결과가 항상 같다.
 * 기준시각은 호출자가 넘긴 시각(주입 Clock)이다. 모드는 항상 MOCK이며 실제 시세로 표시되지 않는다(INV-13).
 *
 * <p>장애 시나리오(TEST 2장)는 local/test에서만 바꾼다. 운영 API로 노출하지 않는다.
 * 테스트가 호출 횟수와 보낸 내용을 확인할 수 있도록 호출을 기록한다.
 */
public class MockMarketDataAdapter implements MarketDataAdapter {

    public enum Scenario {
        NORMAL,
        SLOW_RESPONSE,
        TIMEOUT_ONCE,
        RATE_LIMIT_ONCE,
        AUTH_EXPIRED,
        /** 일부 종목(Y)의 가격이 없다. */
        PARTIAL_PRICES,
        /** 제공자가 종목(Z)을 모른다. */
        UNKNOWN_INSTRUMENT,
        /** 기준시각이 48시간 전이다. */
        STALE_AS_OF,
        FX_MISSING,
        /** 종목(Z)이 상장폐지됐다. */
        DELISTED_INSTRUMENT
    }

    private record Listing(
            String providerInstrumentId, String mic, String symbol, String name, Currency currency, String assetType,
            BigDecimal price) {
    }

    private static final String PARTIAL_SYMBOL = "KHY";
    private static final String TROUBLED_SYMBOL = "KHZ";

    private final Map<String, Listing> listings = new LinkedHashMap<>();
    private final Map<String, BigDecimal> fxRates = new LinkedHashMap<>();
    private final List<Set<InstrumentRef>> priceCalls = new CopyOnWriteArrayList<>();
    private final List<Set<Currency>> fxCalls = new CopyOnWriteArrayList<>();
    private final AtomicBoolean failedOnce = new AtomicBoolean();
    private volatile Scenario scenario = Scenario.NORMAL;
    private volatile Duration slowDelay = Duration.ofSeconds(3);

    public MockMarketDataAdapter() {
        try (InputStream in = MockMarketDataAdapter.class.getResourceAsStream("/mock-market-data/fixture.json")) {
            JsonNode root = JsonMapper.builder().build().readTree(in);
            for (JsonNode node : root.path("instruments")) {
                // 가격은 문자열에서 바로 Decimal로 읽는다(부동소수점 파싱 금지).
                Listing listing = new Listing(
                        node.path("providerInstrumentId").asString(), node.path("mic").asString(),
                        node.path("symbol").asString(), node.path("name").asString(),
                        Currency.getInstance(node.path("currency").asString()), node.path("assetType").asString(),
                        new BigDecimal(node.path("price").asString()));
                listings.put(listing.providerInstrumentId(), listing);
            }
            root.path("fxRates").propertyNames()
                    .forEach(code -> fxRates.put(code, new BigDecimal(root.path("fxRates").path(code).asString())));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void use(Scenario next) {
        this.scenario = next;
        this.failedOnce.set(false);
    }

    public void slowDelay(Duration delay) {
        this.slowDelay = delay;
    }

    public void resetRecording() {
        priceCalls.clear();
        fxCalls.clear();
    }

    public List<Set<InstrumentRef>> priceCalls() {
        return List.copyOf(priceCalls);
    }

    public List<Set<Currency>> fxCalls() {
        return List.copyOf(fxCalls);
    }

    @Override
    public MarketDataCapabilities capabilities() {
        return new MarketDataCapabilities(
                "MOCK", MarketDataMode.MOCK, Set.of("XKRX", "XNAS"), true, Set.of(PriceType.LAST, PriceType.CLOSE),
                new RateLimitPolicy(10));
    }

    @Override
    public PriceResult getPrices(Set<InstrumentRef> instruments, Instant valuationAt, PricePolicy policy) {
        priceCalls.add(Set.copyOf(instruments));
        failIfScenarioSaysSo();
        Instant asOf = scenario == Scenario.STALE_AS_OF ? valuationAt.minus(Duration.ofHours(48)) : valuationAt;
        List<PriceResult.Item> items = new ArrayList<>();
        List<PriceResult.Missing> missing = new ArrayList<>();
        for (InstrumentRef ref : instruments) {
            Listing listing = listings.get(ref.providerInstrumentId());
            String reason = null;
            if (listing == null) {
                reason = "UNKNOWN_INSTRUMENT";
            } else if (scenario == Scenario.PARTIAL_PRICES && PARTIAL_SYMBOL.equals(listing.symbol())) {
                reason = "NO_PRICE";
            } else if (scenario == Scenario.UNKNOWN_INSTRUMENT && TROUBLED_SYMBOL.equals(listing.symbol())) {
                reason = "UNKNOWN_INSTRUMENT";
            } else if (scenario == Scenario.DELISTED_INSTRUMENT && TROUBLED_SYMBOL.equals(listing.symbol())) {
                reason = "DELISTED";
            }
            if (reason != null) {
                missing.add(new PriceResult.Missing(ref.instrumentId(), reason));
            } else {
                items.add(new PriceResult.Item(
                        ref.instrumentId(), listing.price(), listing.currency(), policy.priceType(), asOf));
            }
        }
        return new PriceResult(items, missing, List.of());
    }

    @Override
    public FxResult getFxRates(Set<Currency> quoteCurrencies, Currency base, Instant valuationAt) {
        fxCalls.add(Set.copyOf(quoteCurrencies));
        failIfScenarioSaysSo();
        Instant asOf = scenario == Scenario.STALE_AS_OF ? valuationAt.minus(Duration.ofHours(48)) : valuationAt;
        List<FxResult.Item> items = new ArrayList<>();
        List<FxResult.Missing> missing = new ArrayList<>();
        for (Currency quote : quoteCurrencies) {
            BigDecimal rate = fxRates.get(quote.getCurrencyCode());
            if (rate == null || scenario == Scenario.FX_MISSING || !"KRW".equals(base.getCurrencyCode())) {
                missing.add(new FxResult.Missing(quote, "NO_RATE"));
            } else {
                items.add(new FxResult.Item(quote, rate, asOf));
            }
        }
        return new FxResult(items, missing);
    }

    @Override
    public InstrumentMasterPage listInstruments(String market, String pageCursor) {
        failIfScenarioSaysSo();
        // 페이지 넘김을 흉내 내기 위해 두 건씩 준다.
        List<Listing> inMarket = listings.values().stream()
                .filter(listing -> listing.mic().equals(market))
                .filter(listing -> !(scenario == Scenario.DELISTED_INSTRUMENT
                        && TROUBLED_SYMBOL.equals(listing.symbol())))
                .toList();
        int from = pageCursor == null ? 0 : Integer.parseInt(pageCursor);
        int to = Math.min(from + 2, inMarket.size());
        List<InstrumentMasterPage.Item> items = inMarket.subList(Math.min(from, to), to).stream()
                .map(listing -> new InstrumentMasterPage.Item(
                        listing.providerInstrumentId(), listing.mic(), listing.symbol(), listing.name(),
                        listing.currency(), listing.assetType(), null))
                .toList();
        return new InstrumentMasterPage(items, to < inMarket.size() ? Integer.toString(to) : null);
    }

    /**
     * 날짜로 정해지는 가짜 종가: 평일마다 기준가의 ±2% 안에서 움직인다. 같은 종목·날짜는 언제나 같은 값이다.
     */
    @Override
    public List<DailyClose> getDailyCloses(InstrumentRef instrument, LocalDate from, LocalDate to) {
        failIfScenarioSaysSo();
        Listing listing = listings.get(instrument.providerInstrumentId());
        List<DailyClose> closes = new ArrayList<>();
        if (listing == null) {
            return closes;
        }
        int salt = listing.symbol().chars().sum();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            if (day.getDayOfWeek().getValue() <= 5) {
                BigDecimal close = dailyClose(listing.price(), salt, day);
                // 시가는 앞 평일의 종가, 고가·저가는 둘의 바깥 0.5%.
                BigDecimal open = dailyClose(listing.price(), salt, day.minusDays(day.getDayOfWeek().getValue() == 1 ? 3 : 1));
                closes.add(new DailyClose(
                        day, open, open.max(close).multiply(new BigDecimal("1.005")).stripTrailingZeros(),
                        open.min(close).multiply(new BigDecimal("0.995")).stripTrailingZeros(), close,
                        listing.currency()));
            }
        }
        return closes;
    }

    static BigDecimal dailyClose(BigDecimal base, int salt, LocalDate day) {
        long permille = 1000 + Math.floorMod(day.toEpochDay() * 37 + salt, 41) - 20;
        return base.multiply(BigDecimal.valueOf(permille)).movePointLeft(3).stripTrailingZeros();
    }

    private void failIfScenarioSaysSo() {
        switch (scenario) {
            case AUTH_EXPIRED -> throw new MarketDataException(MarketDataException.Kind.AUTH_FAILED, 0);
            case TIMEOUT_ONCE -> {
                if (failedOnce.compareAndSet(false, true)) {
                    throw new MarketDataException(MarketDataException.Kind.TIMEOUT, 0);
                }
            }
            case RATE_LIMIT_ONCE -> {
                if (failedOnce.compareAndSet(false, true)) {
                    throw new MarketDataException(MarketDataException.Kind.RATE_LIMITED, 2);
                }
            }
            case SLOW_RESPONSE -> {
                try {
                    Thread.sleep(slowDelay.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            default -> {
            }
        }
    }
}
