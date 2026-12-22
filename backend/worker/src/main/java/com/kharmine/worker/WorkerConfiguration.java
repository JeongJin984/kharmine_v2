package com.kharmine.worker;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.jobs.LightweightTaskRunner;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.jobs.SchedulePlanner;
import com.kharmine.common.application.jobs.ScheduleStore;
import com.kharmine.common.application.marketdata.InstrumentSynchronizer;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.PriceFetcher;
import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import com.kharmine.common.application.marketdata.ProviderRateLimiter;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.persistence.jobs.OperationalGauges;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter;
import java.time.Clock;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * worker 프로세스에만 있는 객체들: 시세 제공자 어댑터, 호출 한도, 가격 수집, 스케줄 등록.
 * api·admin 프로세스에는 이 설정이 없으므로 제공자를 부를 방법이 없다(D-14).
 */
@Configuration(proxyBeanMethods = false)
public class WorkerConfiguration {

    /**
     * 설정으로 고른 제공자 하나. 실연동이 없는 제공자는 가짜로 성공시키지 않고 시작을 막는다(SPEC 13장).
     * P1에서 LS_SEC 어댑터를 추가한다.
     */
    @Bean
    MarketDataAdapter marketDataAdapter(@Value("${MARKET_DATA_PROVIDER:MOCK}") String provider) {
        if ("MOCK".equals(provider)) {
            return new MockMarketDataAdapter();
        }
        throw new IllegalStateException(
                "PROVIDER_NOT_IMPLEMENTED: market data provider '" + provider + "' has no adapter yet.");
    }

    @Bean
    ProviderRateLimiter providerRateLimiter(Clock clock, MarketDataAdapter adapter) {
        return new ProviderRateLimiter(clock, adapter.capabilities().rateLimitPolicy().requestsPerSecond());
    }

    @Bean
    @ConditionalOnMissingBean
    Sleeper sleeper() {
        return duration -> {
            try {
                Thread.sleep(duration.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
    }

    @Bean
    WorkerIdentity workerIdentity() {
        return new WorkerIdentity("worker-" + UUID.randomUUID());
    }

    @Bean
    PriceFetcher priceFetcher(
            MarketDataAdapter adapter, MarketDataStore store, ProviderRateLimiter limiter, Ids ids, Clock clock,
            Sleeper sleeper) {
        return new PriceFetcher(adapter, store, limiter, ids, clock, sleeper);
    }

    @Bean
    InstrumentSynchronizer instrumentSynchronizer(
            MarketDataAdapter adapter, MarketDataStore store, ProviderRateLimiter limiter, Clock clock,
            Sleeper sleeper) {
        return new InstrumentSynchronizer(adapter, store, limiter, clock, sleeper);
    }

    @Bean
    LightweightTaskRunner lightweightTaskRunner(
            JobQueue queue, PriceFetcher fetcher, PortfolioEvaluator evaluator, RecalculationRequests recalculations,
            BadgeService badges, Clock clock, WorkerIdentity identity) {
        return new LightweightTaskRunner(queue, fetcher, evaluator, recalculations, badges, clock, identity.id());
    }

    /** DB 상태 지표는 worker 하나만 낸다. */
    @Bean
    OperationalGauges operationalGauges(JdbcClient jdbc, Clock clock) {
        return new OperationalGauges(jdbc, clock, AssetValuation.FRESH_WINDOW);
    }

    @Bean
    SchedulePlanner schedulePlanner(
            ScheduleStore schedules, JobQueue queue, MarketDataStore store, Ids ids, Clock clock,
            TransactionTemplate tx) {
        return new SchedulePlanner(schedules, queue, store, ids, clock, tx);
    }

    /** 이 프로세스의 이름. 큐 임대의 주인 표시로 쓴다. */
    public record WorkerIdentity(String id) {
    }
}
