package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.domain.marketdata.DailyClose;
import com.kharmine.common.domain.portfolio.ReturnSeries.Bar;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 종목별 일별 종가 저장소 (DB daily_close, ADR 0041). */
public interface DailyCloseStore {

    /** @param sources 이 구간에 쓰인 가격 출처(MOCK·LIVE) */
    record Closes(Map<UUID, NavigableMap<LocalDate, Bar>> byInstrument, Set<String> sources) {
    }

    Optional<LocalDate> lastTradeDate(UUID instrumentId);

    /** 같은 (종목, 거래일)이 있으면 덮어쓴다. */
    void upsert(UUID instrumentId, DailyClose close, ProviderRef provider, Instant fetchedAt);

    /** 양 끝 포함. 종가가 하나도 없는 종목은 결과에 없다. */
    Closes closes(Collection<UUID> instrumentIds, LocalDate from, LocalDate to);
}
