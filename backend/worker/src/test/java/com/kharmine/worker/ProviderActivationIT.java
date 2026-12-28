package com.kharmine.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.jobs.JobAdminStore;
import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.MarketDataAdapter;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.marketdata.PriceType;
import com.kharmine.common.integrations.marketdata.ls.LsSecMarketDataAdapter;
import com.kharmine.common.testsupport.KharmineMySql;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** 제공자를 바꿀 때 모의 가격이 실제 시세로 남지 않는지(INV-13). 네트워크는 쓰지 않는다. */
@SpringBootTest(properties = "kharmine.worker.loops-enabled=false")
@Import(WorkerTestSupport.class)
class ProviderActivationIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @Autowired
    JdbcClient jdbc;
    @Autowired
    MarketDataAdapter mock;
    @Autowired
    MarketDataStore store;
    @Autowired
    com.kharmine.common.application.ledger.LedgerStore ledger;
    @Autowired
    JobQueue queue;
    @Autowired
    JobAdminStore jobs;
    @Autowired
    Ids ids;
    @Autowired
    Clock clock;
    @Autowired
    TransactionTemplate tx;

    private ProviderActivation activation(MarketDataAdapter adapter) {
        return new ProviderActivation(adapter, store, queue, jobs, ids, clock, tx);
    }

    private MarketDataAdapter live() {
        return new LsSecMarketDataAdapter(LsSecMarketDataAdapter.BASE_URL, "k", "s", false, clock, duration -> { });
    }

    @AfterEach
    void backToMock() {
        activation(mock).activate();
        jdbc.sql("UPDATE job_task SET status = 'CANCELLED' WHERE status = 'QUEUED'").update();
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status = 'QUEUED'").update();
    }

    private long queuedSyncs() {
        return jdbc.sql("SELECT COUNT(*) FROM job_request WHERE job_type = 'INSTRUMENT_SYNC' AND status = 'QUEUED'")
                .query(Long.class).single();
    }

    @Test
    @DisplayName("INV-13 실제 제공자로 바꾸면 모의 가격·환율이 최신 값에서 내려가고, 종목 동기화를 한 번만 요청한다")
    void switchingToLiveDropsMockPrices() {
        jdbc.sql("UPDATE job_request SET status = 'CANCELLED' WHERE status IN ('QUEUED', 'RUNNING')").update();
        Instant now = clock.instant();
        String symbol = "SW" + UUID.randomUUID().toString().substring(0, 6);
        Currency usd = Currency.getInstance("USD");
        store.upsertInstrument(new InstrumentMasterPage.Item(
                "SWITCH:" + symbol, "XKRX", symbol, symbol, Currency.getInstance("KRW"), "STOCK", null),
                store.activeProvider(), now, LocalDate.of(2026, 1, 2));
        UUID instrument = UuidV7.fromBytes(jdbc.sql("SELECT id FROM instrument WHERE symbol = ?").param(symbol)
                .query(byte[].class).single());
        store.applyPrice(ids.next(), new PriceResult.Item(
                instrument, BigDecimal.TEN, Currency.getInstance("KRW"), PriceType.LAST, now), store.activeProvider(), now);
        store.applyFx(ids.next(), new FxResult.Item(usd, new BigDecimal("1300"), now), store.activeProvider(), now);
        assertThat(store.priceQuotes(List.of(instrument))).hasSize(1);

        activation(live()).activate();

        assertThat(store.activeProvider().code()).isEqualTo("LS_SEC");
        assertThat(store.activeProvider().mode()).isEqualTo(MarketDataMode.LIVE);
        assertThat(store.priceQuotes(List.of(instrument))).isEmpty();
        assertThat(store.fxQuotes(List.of("USD"))).isEmpty();
        // 60초 캐시에도 걸리지 않아야 새 제공자에게 바로 받는다.
        assertThat(store.priceLastFetchedAt(List.of(instrument))).isEmpty();
        // 모의 종목 코드를 실제 제공자에게 보내지 않는다.
        assertThat(store.targets(List.of(instrument)).getFirst().providerInstrumentId()).isNull();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_snapshot WHERE instrument_id = ?")
                .param(UuidV7.toBytes(instrument)).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT JSON_EXTRACT(capabilities, '$.supportedMarkets[0]') FROM market_data_provider "
                + "WHERE active = TRUE").query(String.class).single()).isEqualTo("\"XKRX\"");
        assertThat(queuedSyncs()).isEqualTo(1);

        // 실제 시세에서는 가상 종목이 검색되지 않는다. 모의로 돌아가면 다시 보인다.
        jdbc.sql("""
                        INSERT IGNORE INTO provider_instrument_map (provider_id, provider_instrument_id, instrument_id, valid_from)
                        SELECT id, ?, ?, '2026-01-02' FROM market_data_provider WHERE mode = 'MOCK'
                        """).params("SWITCH:" + symbol, UuidV7.toBytes(instrument)).update();
        assertThat(ledger.searchInstruments(null, symbol, 5)).isEmpty();
        activation(mock).activate();
        assertThat(ledger.searchInstruments(null, symbol, 5)).hasSize(1);
        activation(live()).activate();

        // 다시 시작해도 아무것도 지우지 않고 요청도 더 만들지 않는다.
        store.applyPrice(ids.next(), new PriceResult.Item(
                instrument, BigDecimal.ONE, Currency.getInstance("KRW"), PriceType.LAST, now), store.activeProvider(), now);
        activation(live()).activate();
        assertThat(store.priceQuotes(List.of(instrument))).hasSize(1);
        assertThat(queuedSyncs()).isEqualTo(1);
    }
}
