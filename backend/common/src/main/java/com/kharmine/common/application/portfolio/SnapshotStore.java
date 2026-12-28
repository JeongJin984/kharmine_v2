package com.kharmine.common.application.portfolio;

import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Item;
import com.kharmine.common.domain.valuation.AssetValuation.CalculationStatus;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 평가 입력 읽기와 평가 스냅샷 저장 (DB 6장, ARCH 12.4). */
public interface SnapshotStore {

    /**
     * 배정된 슬롯 하나의 보유. {@code currency}는 종목이면 상장 통화, 현금이면 그 통화다.
     * {@link #slotsAllocatedAt}의 결과에서는 {@code quantity}가 null이다(원장에서 따로 계산한다).
     *
     * @param allocatedQuantity 나눠 배정한 수량. null이면 전량
     * @param averageCost 이 포트폴리오에 담은 평균 단가. 현금이거나 모르면 null. 지금 값이며 과거 재계산에는 쓰지 않는다
     * @param quantity 이 포트폴리오의 몫
     */
    record AllocatedHolding(
            UUID allocationId,
            UUID assetSlotId,
            UUID accountId,
            long accountLedgerGeneration,
            SlotKind kind,
            UUID instrumentId,
            String currency,
            BigDecimal allocatedQuantity,
            BigDecimal averageCost,
            BigDecimal quantity) {

        /** 보유 수량에서 이 포트폴리오의 몫을 정한다. */
        public AllocatedHolding ofHolding(BigDecimal held) {
            return withQuantity(allocatedQuantity == null ? held : allocatedQuantity.min(held.max(BigDecimal.ZERO)));
        }

        public AllocatedHolding withQuantity(BigDecimal value) {
            return new AllocatedHolding(
                    allocationId, assetSlotId, accountId, accountLedgerGeneration, kind, instrumentId, currency,
                    allocatedQuantity, averageCost, value);
        }
    }

    /** 가격 또는 환율과, 그것이 온 스냅샷 행. */
    record QuoteRef(UUID snapshotId, long generation, Quote quote) {
    }

    record InputReference(String type, UUID id, Instant sourceAsOf, Long generation) {
    }

    record NewSnapshot(
            UUID id,
            UUID portfolioId,
            Instant valuationAt,
            UUID planVersionId,
            String inputHash,
            String calculationVersion,
            long generation,
            BigDecimal totalValueKrw,
            BigDecimal knownValueKrw,
            CalculationStatus status,
            Freshness freshness,
            PriceSource priceSource,
            Instant priceAsOfMin,
            Instant priceAsOfMax,
            List<UUID> unknownAssetSlotIds,
            List<UUID> excludedAssetSlotIds,
            List<Item> items,
            List<InputReference> references) {
    }

    record SnapshotRow(
            UUID id,
            UUID portfolioId,
            Instant valuationAt,
            Instant createdAt,
            UUID planVersionId,
            Integer planVersionNo,
            String inputHash,
            long generation,
            BigDecimal totalValueKrw,
            BigDecimal knownValueKrw,
            CalculationStatus status,
            Freshness freshness,
            PriceSource priceSource,
            Instant priceAsOfMin,
            Instant priceAsOfMax,
            List<UUID> unknownAssetSlotIds,
            List<UUID> excludedAssetSlotIds,
            String redactionReason,
            Instant redactedAt) {
    }

    /** 활성 배정의 현재 보유(보유 캐시 기준). */
    List<AllocatedHolding> currentHoldings(UUID portfolioId);

    /** 그 시각에 유효했던 배정의 슬롯. 수량은 채우지 않는다. */
    List<AllocatedHolding> slotsAllocatedAt(UUID portfolioId, Instant at);

    Map<UUID, QuoteRef> currentPrices(Collection<UUID> instrumentIds);

    Map<String, QuoteRef> currentFxRates(Collection<String> currencies);

    /** 그 시각 이전의 가장 최근 가격(없으면 빠진다). 현재 가격으로 대신하지 않는다. */
    Map<UUID, QuoteRef> pricesAt(Collection<UUID> instrumentIds, Instant at);

    Map<String, QuoteRef> fxRatesAt(Collection<String> currencies, Instant at);

    /** 활성 제공자가 지원하지 않는다고 표시된 종목. */
    Set<UUID> unsupportedInstruments(Collection<UUID> instrumentIds);

    /**
     * 스냅샷을 저장한다. 같은 입력·계획·계산 버전의 스냅샷이 이미 있으면 새로 만들지 않고 그 ID를 돌려준다.
     */
    UUID saveSnapshot(NewSnapshot snapshot, Instant now);

    /**
     * 포트폴리오의 최신 스냅샷 포인터를 옮긴다. 지금 가리키는 스냅샷보다 입력이 오래된 결과면 옮기지 않는다(INV-10).
     *
     * @return 옮겼으면 true
     */
    boolean advanceCurrentSnapshot(UUID portfolioId, UUID snapshotId, long generation);

    Optional<SnapshotRow> findSnapshot(UUID snapshotId, UUID portfolioId);

    List<Item> itemsOf(UUID snapshotId);

    List<InputReference> referencesOf(UUID snapshotId);

    /** 최근 것부터. */
    List<SnapshotRow> listSnapshots(UUID portfolioId, int limit);

    /**
     * 그 계좌의 자산이 들어간 스냅샷의 금액·비중·이탈을 비운다(계좌 삭제, INV-05의 유일한 예외).
     * 평가 시각·계획 버전·상태는 그대로 두고, 그 계좌·슬롯·배정을 가리키는 참조 행은 지운다.
     * 비운 스냅샷 수를 돌려준다.
     */
    int redactSnapshotsOfAccount(UUID accountId, String reason, Instant now);
}
