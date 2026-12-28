package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.marketdata.MarketDataStore.InstrumentTarget;
import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.PricePolicy;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

/**
 * 제공자에서 가격·환율을 받아 저장한다. 화면 갱신(PRICE_REFRESH)과 매일 전체 갱신(PRICE_SYNC)이 함께 쓴다.
 * worker 프로세스에서만 만들어진다. api·admin에는 이 객체도 어댑터도 없다(D-14).
 *
 * <ul>
 *   <li>캐시: 최근 TTL(기본 60초) 안에 받은 종목은 건너뛴다(화면 갱신만).</li>
 *   <li>single-flight: 다른 작업이 받고 있는 종목은 부르지 않고 그 결과를 기다린다.</li>
 *   <li>전역 한도: 모든 호출은 {@link ProviderRateLimiter}를 거친다.</li>
 *   <li>일부 실패: 성공한 종목만 새 가격, 실패 종목은 마지막 가격 유지 + 실패 시각(0원 아님).</li>
 *   <li>제공자에게는 종목 식별자만 보낸다. 사용자·계좌·수량은 보내지 않는다(INV-11).</li>
 * </ul>
 */
public class PriceFetcher {

    /** 기다리는 방법. 테스트는 실제로 자지 않는 구현을 넣는다. */
    public interface Sleeper {
        void sleep(Duration duration);
    }

    public record Outcome(int target, int success, int failed, int skipped, String errorCode) {

        public boolean nothingFailed() {
            return failed == 0 && errorCode == null;
        }
    }

    public static final int MAX_ATTEMPTS = 3;
    private static final Duration INFLIGHT_LIFETIME = Duration.ofSeconds(60);
    private static final int MAX_BATCH_SIZE = 50;
    private static final Currency KRW = Currency.getInstance("KRW");

    private final MarketDataAdapter adapter;
    private final MarketDataStore store;
    private final ProviderRateLimiter limiter;
    private final Ids ids;
    private final Clock clock;
    private final Sleeper sleeper;

    public PriceFetcher(
            MarketDataAdapter adapter, MarketDataStore store, ProviderRateLimiter limiter, Ids ids, Clock clock,
            Sleeper sleeper) {
        this.adapter = adapter;
        this.store = store;
        this.limiter = limiter;
        this.ids = ids;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * @param honorCache true면 TTL 안에 받은 종목·통화를 건너뛴다
     * @param dryRun true면 제공자는 부르되 아무것도 저장하지 않는다(INV-19)
     * @param mayApply 결과를 반영해도 되는지(임대를 아직 갖고 있는지). false면 반영하지 않고 끝낸다
     */
    public Outcome fetch(
            UUID jobRequestId, Set<UUID> instrumentIds, Set<String> currencies, boolean honorCache, boolean dryRun,
            BooleanSupplier mayApply) {
        ProviderRef provider = store.activeProvider();
        Duration ttl = Duration.ofSeconds(store.settings().priceCacheTtlSeconds());
        int target = instrumentIds.size() + currencies.size();
        int success = 0;
        int failed = 0;
        int skipped = 0;

        // --- 종목 가격 ---
        List<InstrumentTarget> targets = store.targets(instrumentIds);
        Map<UUID, Instant> lastFetched = store.priceLastFetchedAt(instrumentIds);
        List<InstrumentTarget> toFetch = new ArrayList<>();
        List<UUID> waitingOnOthers = new ArrayList<>();
        Set<UUID> known = targets.stream().map(InstrumentTarget::instrumentId).collect(Collectors.toSet());
        failed += (int) instrumentIds.stream().filter(id -> !known.contains(id)).count();
        for (InstrumentTarget instrument : targets) {
            Instant now = clock.instant();
            if (instrument.providerInstrumentId() == null) {
                // 제공자 코드가 없는 종목은 받을 수 없다. 가격을 지어내지 않는다.
                failed++;
                if (!dryRun) {
                    store.markPriceFailure(instrument.instrumentId(), now);
                }
            } else if (honorCache && isFresh(lastFetched.get(instrument.instrumentId()), now, ttl)) {
                skipped++;
            } else {
                toFetch.add(instrument);
            }
        }

        // 한 묶음은 1초에 부를 수 있는 만큼이다(ARCH 12.1). "받는 중" 표시도 묶음 단위로 해서,
        // 긴 전체 갱신이 아직 부르지 않은 종목 때문에 화면 요청이 기다리지 않게 한다.
        int batchSize = Math.min(MAX_BATCH_SIZE, adapter.capabilities().rateLimitPolicy().requestsPerSecond());
        String errorCode = null;
        for (int from = 0; from < toFetch.size(); from += batchSize) {
            List<InstrumentTarget> planned = toFetch.subList(from, Math.min(from + batchSize, toFetch.size()));
            if (errorCode != null) {
                // 앞 묶음에서 제공자 전체가 실패했다. 남은 종목은 부르지 않고 실패로 남긴다.
                failed += planned.size();
                if (!dryRun) {
                    Instant now = clock.instant();
                    planned.forEach(t -> store.markPriceFailure(t.instrumentId(), now));
                }
                continue;
            }
            List<InstrumentTarget> batch = new ArrayList<>();
            try {
                // 앞 묶음을 받는 사이 다른 작업이 이미 받았을 수 있다.
                Map<UUID, Instant> latest = honorCache && from > 0
                        ? store.priceLastFetchedAt(planned.stream().map(InstrumentTarget::instrumentId).toList())
                        : Map.of();
                for (InstrumentTarget instrument : planned) {
                    Instant now = clock.instant();
                    if (isFresh(latest.get(instrument.instrumentId()), now, ttl)) {
                        skipped++;
                    } else if (dryRun || store.beginFetch(
                            instrument.instrumentId(), jobRequestId, now, now.plus(INFLIGHT_LIFETIME))) {
                        batch.add(instrument);
                    } else {
                        waitingOnOthers.add(instrument.instrumentId());
                    }
                }
                if (batch.isEmpty()) {
                    continue;
                }
                Set<InstrumentRef> refs = batch.stream()
                        .map(t -> new InstrumentRef(t.instrumentId(), t.providerInstrumentId(), t.venueMic(), t.symbol()))
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                PriceResult result;
                try {
                    result = pricesWithRetry(refs);
                } catch (MarketDataException e) {
                    errorCode = "PROVIDER_" + e.kind().name();
                    failed += batch.size();
                    if (!dryRun) {
                        Instant now = clock.instant();
                        batch.forEach(t -> store.markPriceFailure(t.instrumentId(), now));
                    }
                    continue;
                }
                if (!mayApply.getAsBoolean()) {
                    // 임대를 잃었다. 다른 워커가 이어받았으므로 이 결과는 버린다.
                    return new Outcome(target, success, failed + batch.size(), skipped, "LEASE_LOST");
                }
                Instant fetchedAt = clock.instant();
                Set<UUID> returned = new HashSet<>();
                for (PriceResult.Item item : result.items()) {
                    if (!refs.stream().anyMatch(ref -> ref.instrumentId().equals(item.instrumentId()))
                            || !returned.add(item.instrumentId())) {
                        continue;
                    }
                    success++;
                    if (!dryRun) {
                        store.applyPrice(ids.next(), item, provider, fetchedAt);
                    }
                }
                for (InstrumentTarget instrument : batch) {
                    if (!returned.contains(instrument.instrumentId())) {
                        failed++;
                        if (!dryRun) {
                            store.markPriceFailure(instrument.instrumentId(), fetchedAt);
                        }
                    }
                }
                if (!dryRun) {
                    // 제공자가 모르는 종목은 매핑 문제로 격리한다(미확인 종목 → missing + 격리, ARCH 12.3).
                    result.missing().stream()
                            .filter(missing -> "UNKNOWN_INSTRUMENT".equals(missing.reason()))
                            .forEach(missing -> store.quarantineUnmapped(provider.id(), missing.instrumentId(), fetchedAt));
                }
            } finally {
                if (!dryRun) {
                    batch.forEach(t -> store.endFetch(t.instrumentId(), jobRequestId));
                }
            }
        }

        // 다른 작업이 받고 있던 종목: 그 결과가 저장될 때까지 잠깐 기다린다(제공자를 다시 부르지 않는다).
        if (!waitingOnOthers.isEmpty()) {
            Instant startedWaiting = clock.instant();
            Set<UUID> pending = new HashSet<>(waitingOnOthers);
            for (int i = 0; i < 40 && !pending.isEmpty(); i++) {
                Map<UUID, Instant> fetched = store.priceLastFetchedAt(pending);
                pending.removeIf(id -> {
                    Instant at = fetched.get(id);
                    return at != null && !at.isBefore(startedWaiting.minus(ttl));
                });
                if (!pending.isEmpty()) {
                    sleeper.sleep(Duration.ofMillis(250));
                }
            }
            skipped += waitingOnOthers.size() - pending.size();
            failed += pending.size();
        }

        // --- 환율 ---
        if (errorCode == null || !"PROVIDER_AUTH_FAILED".equals(errorCode)) {
            Map<String, Instant> fxFetched = store.fxLastFetchedAt(currencies);
            Set<String> fxToFetch = new LinkedHashSet<>();
            for (String currency : currencies) {
                if (honorCache && isFresh(fxFetched.get(currency), clock.instant(), ttl)) {
                    skipped++;
                } else {
                    fxToFetch.add(currency);
                }
            }
            if (!fxToFetch.isEmpty()) {
                try {
                    FxResult result = callWithRetry(fxToFetch.size(), () -> adapter.getFxRates(
                            fxToFetch.stream().map(Currency::getInstance).collect(Collectors.toSet()), KRW,
                            clock.instant()));
                    if (!mayApply.getAsBoolean()) {
                        return new Outcome(target, success, failed + fxToFetch.size(), skipped, "LEASE_LOST");
                    }
                    Instant fetchedAt = clock.instant();
                    Set<String> returned = new HashSet<>();
                    for (FxResult.Item item : result.items()) {
                        String code = item.quoteCurrency().getCurrencyCode();
                        if (fxToFetch.contains(code) && returned.add(code)) {
                            success++;
                            if (!dryRun) {
                                store.applyFx(ids.next(), item, provider, fetchedAt);
                            }
                        }
                    }
                    for (String currency : fxToFetch) {
                        if (!returned.contains(currency)) {
                            failed++;
                            if (!dryRun) {
                                store.markFxFailure(currency, fetchedAt);
                            }
                        }
                    }
                } catch (MarketDataException e) {
                    errorCode = errorCode == null ? "PROVIDER_" + e.kind().name() : errorCode;
                    failed += fxToFetch.size();
                    if (!dryRun) {
                        Instant now = clock.instant();
                        fxToFetch.forEach(currency -> store.markFxFailure(currency, now));
                    }
                }
            }
        } else {
            failed += currencies.size();
        }
        return new Outcome(target, success, failed, skipped, errorCode);
    }

    /** 묶음을 받되, 일시 장애가 난 종목만 골라 다시 부른다. 이미 받은 가격은 버리지 않는다. */
    private PriceResult pricesWithRetry(Set<InstrumentRef> refs) {
        List<PriceResult.Item> items = new ArrayList<>();
        List<PriceResult.Missing> missing = new ArrayList<>();
        Set<InstrumentRef> remaining = refs;
        for (int attempt = 1; !remaining.isEmpty(); attempt++) {
            Set<InstrumentRef> asked = remaining;
            PriceResult result;
            try {
                result = callWithRetry(asked.size(), () -> adapter.getPrices(
                        asked, clock.instant(), new PricePolicy(PriceType.LAST)));
            } catch (MarketDataException e) {
                if (items.isEmpty() || e.kind() == MarketDataException.Kind.AUTH_FAILED) {
                    throw e;
                }
                asked.forEach(ref -> missing.add(
                        new PriceResult.Missing(ref.instrumentId(), PriceResult.TEMPORARY_FAILURE)));
                break;
            }
            items.addAll(result.items());
            Set<UUID> temporary = result.missing().stream()
                    .filter(m -> PriceResult.TEMPORARY_FAILURE.equals(m.reason()))
                    .map(PriceResult.Missing::instrumentId)
                    .collect(Collectors.toSet());
            boolean again = attempt < MAX_ATTEMPTS && !temporary.isEmpty();
            result.missing().stream()
                    .filter(m -> !again || !temporary.contains(m.instrumentId()))
                    .forEach(missing::add);
            remaining = again
                    ? asked.stream().filter(ref -> temporary.contains(ref.instrumentId()))
                            .collect(Collectors.toCollection(LinkedHashSet::new))
                    : Set.of();
            if (again) {
                Telemetry.providerError(PriceResult.TEMPORARY_FAILURE);
                sleeper.sleep(Duration.ofSeconds(attempt));
            }
        }
        return new PriceResult(items, missing, List.of());
    }

    private interface Call<T> {
        T run();
    }

    /**
     * timeout·일시 장애는 1초·2초(+0~20%) 뒤 다시 시도하고, 한도 초과는 제공자가 알려 준 시간만큼 기다린다.
     * 키 인증 실패는 다시 시도하지 않는다 (ARCH 12.3).
     */
    private <T> T callWithRetry(int permits, Call<T> call) {
        MarketDataException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            limiter.acquire(permits, sleeper);
            try {
                return call.run();
            } catch (MarketDataException e) {
                Telemetry.providerError(e.kind().name());
                last = e;
                if (e.kind() == MarketDataException.Kind.AUTH_FAILED || attempt == MAX_ATTEMPTS) {
                    throw e;
                }
                if (e.kind() == MarketDataException.Kind.RATE_LIMITED) {
                    sleeper.sleep(Duration.ofSeconds(Math.max(1, e.retryAfterSeconds())));
                } else {
                    long baseMillis = 1000L * attempt;
                    long jitter = (long) (baseMillis * 0.2 * Math.abs(jitterSource(attempt)));
                    sleeper.sleep(Duration.ofMillis(baseMillis + jitter));
                }
            }
        }
        throw last;
    }

    /** 0~1. 재현 가능하도록 시각에서 뽑는다(금융 계산이 아니라 대기 시간 흩뜨리기용). */
    private double jitterSource(int attempt) {
        return ((clock.instant().toEpochMilli() / 7 + attempt * 31L) % 100) / 100.0;
    }

    private static boolean isFresh(Instant lastFetchedAt, Instant now, Duration ttl) {
        return lastFetchedAt != null && lastFetchedAt.plus(ttl).isAfter(now);
    }
}
