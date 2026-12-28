package com.kharmine.common.application.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kharmine.common.application.marketdata.MarketDataStore.InstrumentTarget;
import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.application.marketdata.MarketDataStore.Settings;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities.RateLimitPolicy;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** AT-37 일부 종목만 실패했을 때: 받은 가격은 지키고 못 받은 종목만 다시 부른다. */
class PriceFetcherRetryTest {

    private static final Instant NOW = Instant.parse("2026-12-28T03:00:00Z");

    private final MarketDataAdapter adapter = mock(MarketDataAdapter.class);
    private final MarketDataStore store = mock(MarketDataStore.class);
    private final Ids ids = mock(Ids.class);
    private final List<UUID> instruments = IntStream.range(0, 12).mapToObj(i -> new UUID(0, i + 1)).toList();
    private PriceFetcher fetcher;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        when(adapter.capabilities()).thenReturn(new MarketDataCapabilities(
                "LS_SEC", MarketDataMode.LIVE, Set.of("XKRX"), true, Set.of(PriceType.LAST), new RateLimitPolicy(10)));
        when(store.activeProvider()).thenReturn(new ProviderRef(new UUID(9, 9), "LS_SEC", MarketDataMode.LIVE));
        when(store.settings()).thenReturn(new Settings(60, 30));
        when(store.beginFetch(any(), any(), any(), any())).thenReturn(true);
        when(store.priceLastFetchedAt(anyCollection())).thenReturn(Map.of());
        when(store.targets(anyCollection())).thenAnswer(call -> instruments.stream()
                .filter(id -> call.<java.util.Collection<UUID>>getArgument(0).contains(id))
                .map(id -> new InstrumentTarget(id, "c" + id.getLeastSignificantBits(), "XKRX", "s", "KRW"))
                .toList());
        fetcher = new PriceFetcher(
                adapter, store, new ProviderRateLimiter(clock, 10), ids, clock, duration -> { });
    }

    private static PriceResult answer(Set<InstrumentRef> asked, Set<UUID> failing) {
        List<PriceResult.Item> items = new ArrayList<>();
        List<PriceResult.Missing> missing = new ArrayList<>();
        for (InstrumentRef ref : asked) {
            if (failing.contains(ref.instrumentId())) {
                missing.add(new PriceResult.Missing(ref.instrumentId(), PriceResult.TEMPORARY_FAILURE));
            } else {
                items.add(new PriceResult.Item(
                        ref.instrumentId(), BigDecimal.TEN, Currency.getInstance("KRW"), PriceType.LAST, NOW));
            }
        }
        return new PriceResult(items, missing, List.of());
    }

    private PriceFetcher.Outcome fetch(int count) {
        return fetcher.fetch(
                new UUID(7, 7), new LinkedHashSet<>(instruments.subList(0, count)), Set.of(), true, false, () -> true);
    }

    @Test
    void retriesOnlyWhatFailed() {
        List<Integer> sizes = new ArrayList<>();
        when(adapter.getPrices(any(), any(), any())).thenAnswer(call -> {
            Set<InstrumentRef> asked = call.getArgument(0);
            sizes.add(asked.size());
            return answer(asked, sizes.size() == 1 ? Set.of(instruments.get(1)) : Set.of());
        });
        assertThat(fetch(3)).isEqualTo(new PriceFetcher.Outcome(3, 3, 0, 0, null));
        assertThat(sizes).containsExactly(3, 1);
        verify(store, never()).markPriceFailure(any(), any());
    }

    @Test
    void keepsReceivedPricesWhenTheRetryFailsCompletely() {
        when(adapter.getPrices(any(), any(), any()))
                .thenAnswer(call -> answer(call.getArgument(0), Set.of(instruments.get(1))))
                .thenThrow(new MarketDataException(Kind.SERVER_ERROR, 0));
        PriceFetcher.Outcome outcome = fetch(3);
        assertThat(outcome.success()).isEqualTo(2);
        assertThat(outcome.failed()).isEqualTo(1);
        verify(store, times(2)).applyPrice(any(), any(), any(), any());
        verify(store).markPriceFailure(instruments.get(1), NOW);
    }

    @Test
    @DisplayName("키 인증이 실패하면 남은 묶음은 부르지 않고 모두 실패로 남긴다")
    void stopsAfterAuthFailureAndCountsTheRest() {
        when(adapter.getPrices(any(), any(), any())).thenThrow(new MarketDataException(Kind.AUTH_FAILED, 0));
        assertThat(fetch(12)).isEqualTo(new PriceFetcher.Outcome(12, 0, 12, 0, "PROVIDER_AUTH_FAILED"));
        verify(adapter, times(1)).getPrices(any(), any(), any());
        verify(store, times(12)).markPriceFailure(any(), any());
        verify(store, times(10)).endFetch(any(), any());
    }
}
