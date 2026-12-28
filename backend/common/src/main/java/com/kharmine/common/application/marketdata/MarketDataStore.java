package com.kharmine.common.application.marketdata;

import com.kharmine.common.domain.marketdata.FxResult;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.MarketDataCapabilities;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.domain.marketdata.PriceResult;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 시세·환율·종목 마스터 저장소. 구현은 persistence 패키지. 제공자를 부르지 않는다(저장된 값만 다룬다). */
public interface MarketDataStore {

    record ProviderRef(UUID id, String code, MarketDataMode mode) {
    }

    record Settings(int priceCacheTtlSeconds, int refreshButtonCooldownSeconds) {
    }

    /** 시세를 받을 종목. 제공자 코드가 없으면({@code providerInstrumentId == null}) 받을 수 없다. */
    record InstrumentTarget(
            UUID instrumentId, String providerInstrumentId, String venueMic, String symbol, String currency) {
    }

    record MarketStatus(
            MarketDataMode mode, Instant lastSuccessAt, Instant lastFailureAt, int trackedInstruments,
            int staleInstruments) {
    }

    ProviderRef activeProvider();

    /**
     * 이 제공자를 유일한 활성 제공자로 만든다(없으면 등록). 바뀌었으면 다른 제공자가 준 최신 가격·환율 포인터를 비운다.
     * 스냅샷은 이력으로 남는다.
     *
     * @return 활성 제공자가 바뀌었으면 true
     */
    boolean activateProvider(UUID newId, MarketDataCapabilities capabilities);

    /** 활성 제공자의 종목 목록을 한 번이라도 받았는지. */
    boolean activeProviderHasInstruments();

    Settings settings();

    List<InstrumentTarget> targets(Collection<UUID> instrumentIds);

    /** 그 사용자의 활성 계좌가 보유한 종목. {@code accountId}가 있으면 그 계좌만(소유자 조건 포함). */
    Set<UUID> heldInstrumentIds(UUID ownerUserId, UUID accountId);

    /** 그 사용자의 보유에 필요한 KRW 이외 통화(종목 상장 통화와 현금 통화). */
    Set<String> heldForeignCurrencies(UUID ownerUserId, UUID accountId);

    /** 이 통화들의 실제 환율 중 가장 오래된 기준시각. 모의 환율은 고시가 아니므로 빼고, 없으면 비어 있다. */
    Optional<Instant> oldestLiveFxAsOf(Collection<String> currencies);

    /** 매일 전체 갱신 대상: 전 사용자의 활성 계좌 보유 종목(중복 제거). 사용자 정보는 포함하지 않는다. */
    Set<UUID> allHeldInstrumentIds();

    Set<String> allHeldForeignCurrencies();

    Map<UUID, Instant> priceLastFetchedAt(Collection<UUID> instrumentIds);

    Map<String, Instant> fxLastFetchedAt(Collection<String> currencies);

    /** 그 종목을 지금 받고 있다고 표시한다. 다른 작업이 이미 받는 중이면(만료 전) false. */
    boolean beginFetch(UUID instrumentId, UUID jobRequestId, Instant now, Instant expiresAt);

    void endFetch(UUID instrumentId, UUID jobRequestId);

    /**
     * 가격 스냅샷을 넣고, 기준시각이 지금 값보다 새로울 때만 최신 포인터를 옮긴다(오래된 결과가 덮지 못한다).
     *
     * @return 포인터를 옮겼으면 true
     */
    boolean applyPrice(UUID snapshotId, PriceResult.Item item, ProviderRef provider, Instant fetchedAt);

    /** 가격은 그대로 두고 실패 시각만 남긴다(0원으로 만들지 않는다). */
    void markPriceFailure(UUID instrumentId, Instant now);

    /**
     * 제공자가 모른다고 한 종목을 매핑 문제로 격리한다(ARCH 12.3, admin SPEC A10). 같은 문제의 OPEN 행은 하나만 둔다.
     * 이름 유사도로 자동 연결하지 않는다. 운영자가 시세 현황 화면에서 처리한다.
     */
    void quarantineUnmapped(UUID providerId, UUID instrumentId, Instant now);

    boolean applyFx(UUID snapshotId, FxResult.Item item, ProviderRef provider, Instant fetchedAt);

    void markFxFailure(String currency, Instant now);

    Map<UUID, Quote> priceQuotes(Collection<UUID> instrumentIds);

    Map<String, Quote> fxQuotes(Collection<String> currencies);

    MarketStatus status(Instant now);

    /** 종목 마스터 한 건을 카탈로그와 제공자 매핑에 반영한다. 새로 만들었으면 true. */
    boolean upsertInstrument(InstrumentMasterPage.Item item, ProviderRef provider, Instant now, LocalDate today);
}
