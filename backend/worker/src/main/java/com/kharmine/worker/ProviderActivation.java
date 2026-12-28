package com.kharmine.worker;

import com.kharmine.common.application.jobs.JobAdminStore;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 설정으로 고른 제공자를 DB의 활성 제공자로 맞춘다. 작업 루프가 시작되기 전에 한 번 실행된다.
 *
 * <p>제공자가 바뀌면 이전 제공자의 가격은 최신 값에서 내린다. 모의 가격이 실제 시세 화면에 남지 않는다(INV-13).
 * 실제 제공자의 종목 목록이 아직 없으면 07:30을 기다리지 않고 바로 동기화를 요청한다.
 */
@Component
class ProviderActivation implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(ProviderActivation.class);

    private final MarketDataAdapter adapter;
    private final MarketDataStore store;
    private final JobQueue queue;
    private final JobAdminStore jobs;
    private final Ids ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    ProviderActivation(
            MarketDataAdapter adapter, MarketDataStore store, JobQueue queue, JobAdminStore jobs, Ids ids, Clock clock,
            TransactionTemplate tx) {
        this.adapter = adapter;
        this.store = store;
        this.queue = queue;
        this.jobs = jobs;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
    }

    @Override
    public void afterSingletonsInstantiated() {
        activate();
    }

    void activate() {
        MarketDataCapabilities capabilities = adapter.capabilities();
        tx.executeWithoutResult(status -> {
            if (store.activateProvider(ids.next(), capabilities)) {
                log.info("Active market data provider changed. provider={} mode={}", capabilities.providerCode(),
                        capabilities.mode());
            }
            if (capabilities.mode() == MarketDataMode.LIVE && !store.activeProviderHasInstruments()
                    && !jobs.hasActiveRequest(JobType.INSTRUMENT_SYNC)) {
                String parameters = "{\"trigger\":\"PROVIDER_ACTIVATED\"}";
                queue.enqueue(
                        new NewRequest(ids.next(), JobType.INSTRUMENT_SYNC, TriggerSource.SYSTEM,
                                ExecutionMode.SPRING_BATCH, null, null, JobQueue.PRIORITY_BACKGROUND, parameters, null,
                                false),
                        List.of(new NewTask(ids.next(), "SYSTEM", JobType.INSTRUMENT_SYNC.name(), parameters)),
                        clock.instant());
            }
        });
    }
}
