package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/**
 * 종목 마스터 동기화 (INSTRUMENT_SYNC). 제공자의 종목 목록으로 카탈로그와 제공자 코드 매핑을 채운다.
 * 이름이 비슷하다는 이유로 종목을 자동 연결하지 않는다. worker 프로세스에서만 만들어진다.
 */
public class InstrumentSynchronizer {

    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");
    private static final int MAX_PAGES_PER_MARKET = 10_000;
    private static final int HEARTBEAT_EVERY = 200;

    private final MarketDataAdapter adapter;
    private final MarketDataStore store;
    private final ProviderRateLimiter limiter;
    private final Clock clock;
    private final Sleeper sleeper;

    public InstrumentSynchronizer(
            MarketDataAdapter adapter, MarketDataStore store, ProviderRateLimiter limiter, Clock clock,
            Sleeper sleeper) {
        this.adapter = adapter;
        this.store = store;
        this.limiter = limiter;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * @param dryRun true면 제공자는 부르되 카탈로그를 바꾸지 않는다
     * @param mayContinue 작업 임대를 연장하고, 아직 갖고 있는지 돌려준다. 종목이 많아 임대 시간보다 오래 걸릴 수 있다
     */
    public Outcome sync(boolean dryRun, BooleanSupplier mayContinue) {
        ProviderRef provider = store.activeProvider();
        LocalDate today = LocalDate.now(clock.withZone(SERVICE_ZONE));
        int seen = 0;
        int created = 0;
        try {
            for (String market : new TreeSet<>(adapter.capabilities().supportedMarkets())) {
                String cursor = null;
                int seenBefore = seen;
                for (int page = 0; page < MAX_PAGES_PER_MARKET; page++) {
                    limiter.acquire(1, sleeper);
                    InstrumentMasterPage result = adapter.listInstruments(market, cursor);
                    for (InstrumentMasterPage.Item item : result.items()) {
                        if (seen % HEARTBEAT_EVERY == 0 && !mayContinue.getAsBoolean()) {
                            return new Outcome(seen, seen, 0, seen - created, "LEASE_LOST");
                        }
                        seen++;
                        if (!dryRun && store.upsertInstrument(item, provider, clock.instant(), today)) {
                            created++;
                        }
                    }
                    cursor = result.nextCursor();
                    if (cursor == null) {
                        break;
                    }
                }
                if (seen == seenBefore) {
                    // 지원한다고 한 시장의 목록이 비어 있으면 성공이 아니다. 응답 형식이 바뀌었을 수 있다.
                    return new Outcome(seen, seen, 1, 0, "PROVIDER_EMPTY_MASTER");
                }
            }
        } catch (MarketDataException e) {
            Telemetry.providerError(e.kind().name());
            return new Outcome(seen, seen, 1, 0, "PROVIDER_" + e.kind().name());
        }
        // skipped = 이미 있던 종목(새로 만들지 않은 것).
        return new Outcome(seen, seen, 0, seen - created, null);
    }
}
