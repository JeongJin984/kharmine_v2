package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.marketdata.MarketDataStore.InstrumentTarget;
import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.application.marketdata.PriceFetcher.Outcome;
import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.domain.marketdata.DailyClose;
import com.kharmine.common.domain.marketdata.InstrumentRef;
import com.kharmine.common.domain.marketdata.MarketClose;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataException;
import com.kharmine.common.domain.marketdata.MarketDataException.Kind;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/**
 * 일별 종가 동기화 (DAILY_CLOSE_SYNC, ARCH 12.1, ADR 0041). 보유·목표 종목의 일별 종가를 받아 {@code daily_close}에
 * 넣는다. 장이 끝나지 않은 날의 값은 넣지 않는다. worker 프로세스에서만 만들어진다.
 */
public class DailyCloseSynchronizer {

    /** 처음 받는 종목의 과거 범위. 제공자가 한 번에 주는 500거래일 안쪽이다. */
    static final int BACKFILL_DAYS = 700;
    /** 이미 받은 종목은 마지막 저장일보다 이만큼 앞에서 다시 받는다(정정 반영). */
    static final int OVERLAP_DAYS = 7;

    private final MarketDataAdapter adapter;
    private final MarketDataStore store;
    private final DailyCloseStore closes;
    private final ProviderRateLimiter limiter;
    private final Clock clock;
    private final Sleeper sleeper;

    public DailyCloseSynchronizer(
            MarketDataAdapter adapter, MarketDataStore store, DailyCloseStore closes, ProviderRateLimiter limiter,
            Clock clock, Sleeper sleeper) {
        this.adapter = adapter;
        this.store = store;
        this.closes = closes;
        this.limiter = limiter;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * @param dryRun true면 제공자는 부르되 저장하지 않는다
     * @param mayContinue 작업 임대를 연장하고, 아직 갖고 있는지 돌려준다
     */
    public Outcome sync(boolean dryRun, BooleanSupplier mayContinue) {
        ProviderRef provider = store.activeProvider();
        List<InstrumentTarget> targets = store.targets(new TreeSet<>(store.allHeldInstrumentIds()));
        int succeeded = 0;
        int failed = 0;
        int skipped = 0;
        String errorCode = null;
        for (InstrumentTarget target : targets) {
            if (target.providerInstrumentId() == null) {
                // 이 제공자에 없는 종목은 받을 수 없다.
                skipped++;
                continue;
            }
            if (!mayContinue.getAsBoolean()) {
                return new Outcome(targets.size(), succeeded, failed, skipped, "LEASE_LOST");
            }
            Instant now = clock.instant();
            // 어느 시장이든 "오늘"을 넘지 않도록 가장 앞선 시간대의 날짜까지 묻고, 마감 여부는 아래에서 거른다.
            LocalDate to = LocalDate.ofInstant(now, ZoneOffset.ofHours(14));
            LocalDate from = closes.lastTradeDate(target.instrumentId())
                    .map(last -> last.minusDays(OVERLAP_DAYS))
                    .orElse(to.minusDays(BACKFILL_DAYS));
            try {
                limiter.acquire(1, sleeper);
                List<DailyClose> received = adapter.getDailyCloses(
                        new InstrumentRef(
                                target.instrumentId(), target.providerInstrumentId(), target.venueMic(),
                                target.symbol()),
                        from, to);
                for (DailyClose close : received) {
                    if (!dryRun && MarketClose.settled(target.venueMic(), close.tradeDate(), now)) {
                        closes.upsert(target.instrumentId(), close, provider, now);
                    }
                }
                succeeded++;
            } catch (MarketDataException e) {
                Telemetry.providerError(e.kind().name());
                failed++;
                errorCode = "PROVIDER_" + e.kind().name();
                if (e.kind() == Kind.AUTH_FAILED || e.kind() == Kind.RATE_LIMITED) {
                    // 계속 불러도 같은 답이다. 남은 종목은 다음 실행에 받는다.
                    return new Outcome(targets.size(), succeeded, targets.size() - succeeded - skipped, skipped,
                            errorCode);
                }
            }
        }
        return new Outcome(targets.size(), succeeded, failed, skipped, failed > 0 ? errorCode : null);
    }
}
