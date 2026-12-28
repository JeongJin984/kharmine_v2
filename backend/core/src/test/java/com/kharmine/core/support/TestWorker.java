package com.kharmine.core.support;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.ProviderRateLimiter;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter;
import com.kharmine.core.support.TestSupportConfiguration.MutableClock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 테스트 안에서 worker 프로세스가 하는 일을 대신한다. api 프로세스(테스트 대상)의 빈이 아니라 테스트가 직접 만든
 * 객체이므로, api 컨텍스트에는 여전히 시세 제공자 어댑터가 없다.
 * 기다리는 대신 테스트 시계를 앞으로 돌린다(실제로 자지 않는다).
 */
public final class TestWorker {

    public final MockMarketDataAdapter adapter;
    public final List<Duration> slept = new CopyOnWriteArrayList<>();
    public final ProviderRateLimiter limiter;
    public final PriceFetcher fetcher;
    private final JobQueue queue;
    private final MutableClock clock;
    private final PortfolioEvaluator evaluator;
    private final RecalculationRequests recalculations;
    private final BadgeService badges;

    public TestWorker(
            JobQueue queue, MarketDataStore store, Ids ids, MutableClock clock, PortfolioEvaluator evaluator,
            RecalculationRequests recalculations, BadgeService badges) {
        this(queue, store, ids, clock, evaluator, recalculations, badges, new MockMarketDataAdapter());
    }

    public TestWorker(
            JobQueue queue, MarketDataStore store, Ids ids, MutableClock clock, PortfolioEvaluator evaluator,
            RecalculationRequests recalculations, BadgeService badges, MockMarketDataAdapter adapter) {
        this.badges = badges;
        this.queue = queue;
        this.evaluator = evaluator;
        this.recalculations = recalculations;
        this.clock = clock;
        this.adapter = adapter;
        this.limiter = new ProviderRateLimiter(clock, 10);
        this.fetcher = new PriceFetcher(adapter, store, limiter, ids, clock, duration -> {
            slept.add(duration);
            clock.advance(duration);
            // 다른 워커 스레드의 결과를 기다리는 경우를 위해 아주 잠깐은 실제로 쉰다.
            try {
                Thread.sleep(Math.min(duration.toMillis(), 50));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    public LightweightTaskRunner runner(String workerId) {
        return new LightweightTaskRunner(queue, fetcher, evaluator, recalculations, badges, clock, workerId);
    }

    /** 큐가 빌 때까지 처리한다. 처리한 작업 수를 돌려준다. */
    public int drain() {
        LightweightTaskRunner runner = runner("test-worker");
        int processed = 0;
        while (runner.runNext()) {
            processed++;
        }
        return processed;
    }
}
