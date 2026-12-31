package com.kharmine.common.integrations.marketdata.ls;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.PricePolicy;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * 실제 LS 서버와의 계약 테스트(TEST 1·6장). 평소 검사에서는 돌지 않고 {@code ./gradlew :common:liveContractTest}로만 돈다.
 * 키는 {@code .env}에서 직접 읽는다. 키·토큰·응답은 출력하지 않는다. 시세 TR만 부른다.
 */
@Tag("live")
class LsSecLiveContractTest {

    private static LsSecMarketDataAdapter adapter;

    @BeforeAll
    static void connect() throws IOException {
        Path env = Path.of(System.getProperty("kharmine.live.env-file"));
        adapter = new LsSecMarketDataAdapter(
                LsSecMarketDataAdapter.BASE_URL, value(env, "LS_SEC_APP_KEY"), value(env, "LS_SEC_APP_SECRET"), true,
                Clock.systemUTC(), duration -> {
                    try {
                        Thread.sleep(duration.toMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
    }

    private static String value(Path env, String name) throws IOException {
        String found = Files.readAllLines(env).stream()
                .filter(line -> line.startsWith(name + "="))
                .map(line -> line.substring(name.length() + 1).strip())
                .reduce("", (first, last) -> last);
        // 값이 아니라 채워졌는지만 단언한다. 실패 메시지에 키가 나오지 않는다.
        assertThat(found.isEmpty()).as(name + " is empty in .env").isFalse();
        return found;
    }

    private static PriceResult prices(InstrumentRef... refs) {
        return adapter.getPrices(Set.of(refs), Clock.systemUTC().instant(), new PricePolicy(PriceType.LAST));
    }

    @Test
    @DisplayName("국내: 종목 목록에 삼성전자와 ETF가 있고 현재가를 받는다")
    void domestic() {
        InstrumentMasterPage page = adapter.listInstruments("XKRX", null);
        assertThat(page.items()).hasSizeGreaterThan(2_000);
        assertThat(page.items()).anyMatch(item -> item.symbol().equals("005930") && "KR7005930003".equals(item.isin()));
        assertThat(page.items()).anyMatch(item -> item.assetType().equals("ETF"));
        assertThat(page.items().stream().map(InstrumentMasterPage.Item::symbol).distinct().count())
                .isEqualTo(page.items().size());

        PriceResult result = prices(new InstrumentRef(UUID.randomUUID(), "005930", "XKRX", "005930"));
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().getFirst().price()).isPositive();
    }

    @Test
    @DisplayName("없는 종목은 가격이 되지 않는다")
    void unknownDomesticCode() {
        PriceResult result = prices(new InstrumentRef(UUID.randomUUID(), "ZZZZZ9", "XKRX", "ZZZZZ9"));
        assertThat(result.items()).isEmpty();
        assertThat(result.missing()).extracting(PriceResult.Missing::reason).containsExactly("UNKNOWN_INSTRUMENT");
    }

    @Test
    @DisplayName("환율: 달러·엔·위안이 상식적인 범위이고 열흘 안의 고시다. 유로는 없다")
    void exchangeRates() {
        FxResult result = adapter.getFxRates(
                Set.of(Currency.getInstance("USD"), Currency.getInstance("JPY"), Currency.getInstance("EUR"),
                        Currency.getInstance("CNY")),
                Currency.getInstance("KRW"), Clock.systemUTC().instant());
        assertThat(result.missing()).extracting(FxResult.Missing::quoteCurrency)
                .containsExactly(Currency.getInstance("EUR"));
        assertThat(result.items()).hasSize(3).allMatch(item ->
                item.asOf().isAfter(Clock.systemUTC().instant().minus(java.time.Duration.ofDays(10))));
        for (FxResult.Item item : result.items()) {
            switch (item.quoteCurrency().getCurrencyCode()) {
                case "USD" -> assertThat(item.rate()).isBetween(new java.math.BigDecimal("800"), new java.math.BigDecimal("3000"));
                case "JPY" -> assertThat(item.rate()).isBetween(new java.math.BigDecimal("4"), new java.math.BigDecimal("20"));
                default -> assertThat(item.rate()).isBetween(new java.math.BigDecimal("100"), new java.math.BigDecimal("500"));
            }
        }
    }

    private static List<InstrumentMasterPage.Item> master(String market) {
        List<InstrumentMasterPage.Item> items = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            InstrumentMasterPage page = adapter.listInstruments(market, cursor);
            items.addAll(page.items());
            cursor = page.nextCursor();
        } while (cursor != null && ++pages < 100);
        assertThat(cursor).isNull();
        return items;
    }

    @Test
    @DisplayName("해외: 뉴욕·아멕스 목록에 KO(뉴욕)·SPY(아멕스)가 있고 코드가 겹치지 않으며 현재가를 받는다 (ADR 0040)")
    void newYorkAndAmex() {
        List<InstrumentMasterPage.Item> items = master("XNYS");
        assertThat(items.stream().map(InstrumentMasterPage.Item::symbol).collect(Collectors.toSet()))
                .contains("KO", "SPY")
                .hasSize(items.size())
                .hasSizeGreaterThan(5_000);
        assertThat(items).allMatch(item -> item.mic().equals("XNYS") && item.providerInstrumentId().startsWith("81"));
        PriceResult result = prices(
                new InstrumentRef(UUID.randomUUID(), "81KO", "XNYS", "KO"),
                new InstrumentRef(UUID.randomUUID(), "81SPY", "XNYS", "SPY"));
        assertThat(result.items()).hasSize(2).allMatch(item -> item.price().signum() > 0);
    }

    @Test
    @DisplayName("일별 종가: 국내·나스닥·뉴욕 종목의 최근 한 달 치가 날짜순 거래일로 온다 (ADR 0041)")
    void dailyCloses() {
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        for (InstrumentRef ref : List.of(
                new InstrumentRef(UUID.randomUUID(), "005930", "XKRX", "005930"),
                new InstrumentRef(UUID.randomUUID(), "82TSLA", "XNAS", "TSLA"),
                new InstrumentRef(UUID.randomUUID(), "81KO", "XNYS", "KO"))) {
            List<com.kharmine.common.domain.marketdata.DailyClose> closes =
                    adapter.getDailyCloses(ref, today.minusDays(30), today);
            assertThat(closes).as(ref.symbol()).hasSizeBetween(12, 24);
            // 캔들용 시가·고가·저가도 온다.
            assertThat(closes).allMatch(close -> close.open() != null && close.high() != null && close.low() != null
                    && close.high().compareTo(close.low()) >= 0 && close.high().compareTo(close.close()) >= 0
                    && close.low().compareTo(close.close()) <= 0);
            assertThat(closes).allMatch(close -> close.close().signum() > 0
                    && !close.tradeDate().isBefore(today.minusDays(30)) && !close.tradeDate().isAfter(today)
                    && close.tradeDate().getDayOfWeek().getValue() <= 5);
            assertThat(closes.stream().map(com.kharmine.common.domain.marketdata.DailyClose::tradeDate).distinct())
                    .hasSize(closes.size());
            assertThat(closes.getFirst().currency().getCurrencyCode()).isEqualTo(ref.mic().equals("XKRX") ? "KRW" : "USD");
        }
        // 처음 받을 때의 범위(700일)도 한 번에 온다.
        assertThat(adapter.getDailyCloses(
                new InstrumentRef(UUID.randomUUID(), "005930", "XKRX", "005930"), today.minusDays(700), today))
                .hasSizeBetween(440, 500);
    }

    @Test
    @DisplayName("해외: 나스닥 목록에 TSLA·AAPL이 있고 현재가를 받는다")
    void nasdaq() {
        List<InstrumentMasterPage.Item> items = master("XNAS");
        assertThat(items.stream().map(InstrumentMasterPage.Item::symbol).collect(Collectors.toSet()))
                .contains("TSLA", "AAPL")
                .hasSizeGreaterThan(2_000);
        PriceResult result = prices(new InstrumentRef(UUID.randomUUID(), "82TSLA", "XNAS", "TSLA"));
        assertThat(result.items()).hasSize(1);
        assertThat(result.items().getFirst().price()).isPositive();
    }
}
