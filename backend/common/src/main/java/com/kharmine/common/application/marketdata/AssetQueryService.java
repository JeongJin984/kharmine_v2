package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.ledger.LedgerStore.HoldingRow;
import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.application.portfolio.PortfolioStore.SlotAllocation;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PortfolioReturns;
import com.kharmine.common.domain.portfolio.PortfolioReturns.ItemReturn;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.Position;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import com.kharmine.common.domain.valuation.AssetValuation.Summary;
import com.kharmine.common.domain.valuation.AssetValuation.ValuedPosition;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 보유 자산 조회 (SPEC 6장 자산 화면, 9장). 저장된 보유·가격·환율만 읽는다. 제공자를 부르지 않는다(D-14).
 * 평가 계산은 {@link AssetValuation}이 한다.
 */
@Service
public class AssetQueryService {

    /** null인 항목은 조건 없음. */
    public record Filter(
            UUID accountId, String institutionLabel, String market, String currency, UUID instrumentId,
            AllocationStatus allocationStatus) {

        boolean matches(AssetRow row) {
            HoldingRow holding = row.holding();
            AccountRow account = row.account();
            return (allocationStatus == null || allocationStatus == row.allocationStatus())
                    && (accountId == null || accountId.equals(holding.accountId()))
                    && (institutionLabel == null || institutionLabel.equals(account.institutionLabel()))
                    && (market == null || market.equals(holding.venueMic()))
                    && (currency == null || currency.equals(holding.currency()))
                    && (instrumentId == null || instrumentId.equals(holding.instrumentId()));
        }
    }

    public enum AllocationStatus {
        ALLOCATED,
        /** 일부만 배정되고 남은 수량이 있다. */
        PARTIAL,
        UNALLOCATED
    }

    /** {@code allocations}는 그 슬롯의 활성 배정. 전량이면 하나, 나눠 배정했으면 여럿, 미배정이면 비어 있다. */
    public record AssetRow(
            HoldingRow holding, AccountRow account, Quote price, Quote fx, ValuedPosition valuation,
            List<SlotAllocation> allocations) {

        /** 어느 포트폴리오에도 배정하지 않은 수량. */
        public java.math.BigDecimal unallocatedQuantity() {
            java.math.BigDecimal left = holding.quantity();
            for (SlotAllocation allocation : allocations) {
                if (allocation.quantity() == null) {
                    return java.math.BigDecimal.ZERO;
                }
                left = left.subtract(allocation.quantity());
            }
            return left.max(java.math.BigDecimal.ZERO);
        }

        public AllocationStatus allocationStatus() {
            if (allocations.isEmpty()) {
                return AllocationStatus.UNALLOCATED;
            }
            return unallocatedQuantity().signum() > 0 ? AllocationStatus.PARTIAL : AllocationStatus.ALLOCATED;
        }
    }

    /**
     * @param filteredSubtotal 필터에 맞는 항목만의 합
     * @param unfilteredSummary 필터와 무관한 본인 전체 합(필터가 분모를 바꾸지 않는다)
     */
    public record Assets(List<AssetRow> rows, Summary filteredSubtotal, Summary unfilteredSummary, Instant valuedAt) {
    }

    /** 종목별 보기의 한 묶음: 같은 종목(또는 같은 통화의 현금)을 계좌 구분 없이 합친 것. 펼치면 계좌별 항목이다. */
    public record InstrumentGroup(
            SlotKind kind, UUID instrumentId, String currency, java.math.BigDecimal quantity, Summary valuation,
            List<AssetRow> accounts) {
    }

    /**
     * 같은 종목인 행들의 평균 단가와 그 대비 수익률(상장 통화 기준). 환율 변동·수수료·배당·이미 판 손익은 넣지 않는다.
     * 현금이거나 수량이 없으면 둘 다 null이다 (ADR 0024·0025).
     */
    public static ItemReturn returnOf(List<AssetRow> rows) {
        return PortfolioReturns.evaluate(rows.stream()
                        .filter(row -> row.holding().kind() == SlotKind.SECURITY)
                        .map(row -> new PortfolioReturns.Lot(
                                TargetKey.security(row.holding().instrumentId()), row.holding().quantity(),
                                row.holding().averageCost(), row.price() == null ? null : row.price().value(),
                                java.math.BigDecimal.ONE, false))
                        .toList())
                .items().values().stream().findFirst().orElse(new ItemReturn(null, null, null));
    }

    /** 종목별 합산. 합친 수량·평가액은 펼친 계좌별 항목의 합과 같다. */
    public static List<InstrumentGroup> groupByInstrument(List<AssetRow> rows) {
        Map<String, List<AssetRow>> grouped = new java.util.LinkedHashMap<>();
        for (AssetRow row : rows) {
            String key = row.holding().kind() == SlotKind.SECURITY
                    ? "S:" + row.holding().instrumentId()
                    : "C:" + row.holding().currency();
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
        }
        List<InstrumentGroup> groups = new ArrayList<>();
        for (List<AssetRow> members : grouped.values()) {
            HoldingRow first = members.get(0).holding();
            java.math.BigDecimal quantity = members.stream()
                    .map(row -> row.holding().quantity())
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
            groups.add(new InstrumentGroup(
                    first.kind(), first.instrumentId(), first.currency(), quantity,
                    AssetValuation.summarize(members.stream().map(AssetRow::valuation).toList()),
                    List.copyOf(members)));
        }
        return groups;
    }

    private final LedgerStore ledger;
    private final MarketDataStore marketData;
    private final PortfolioStore portfolios;
    private final Clock clock;

    public AssetQueryService(LedgerStore ledger, MarketDataStore marketData, PortfolioStore portfolios, Clock clock) {
        this.ledger = ledger;
        this.portfolios = portfolios;
        this.marketData = marketData;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Assets assets(UUID ownerUserId, Filter filter) {
        Instant now = clock.instant();
        // 보관된 계좌는 자산 화면에 넣지 않는다.
        Map<UUID, AccountRow> accounts = ledger.listAccounts(ownerUserId, AssetAccountStatus.ACTIVE).stream()
                .collect(Collectors.toMap(AccountRow::id, Function.identity()));
        List<HoldingRow> holdings = ledger.holdings(ownerUserId, null).stream()
                .filter(holding -> accounts.containsKey(holding.accountId()))
                .toList();

        Set<UUID> instrumentIds = new HashSet<>();
        Set<String> currencies = new HashSet<>();
        for (HoldingRow holding : holdings) {
            if (holding.instrumentId() != null) {
                instrumentIds.add(holding.instrumentId());
            }
            if (!AssetValuation.BASE_CURRENCY.equals(holding.currency())) {
                currencies.add(holding.currency());
            }
        }
        Map<UUID, Quote> prices = marketData.priceQuotes(instrumentIds);
        Map<String, Quote> rates = marketData.fxQuotes(currencies);

        Map<UUID, List<SlotAllocation>> allocations = portfolios.activeAllocationsOfOwner(ownerUserId).stream()
                .collect(Collectors.groupingBy(SlotAllocation::assetSlotId));

        List<AssetRow> all = new ArrayList<>();
        for (HoldingRow holding : holdings) {
            Quote price = holding.kind() == SlotKind.SECURITY ? prices.get(holding.instrumentId()) : null;
            Quote fx = rates.get(holding.currency());
            ValuedPosition valuation = AssetValuation.value(
                    new Position(holding.assetSlotId(), holding.kind(), holding.currency(), holding.quantity(), price,
                            fx),
                    now);
            all.add(new AssetRow(
                    holding, accounts.get(holding.accountId()), price, fx, valuation,
                    allocations.getOrDefault(holding.assetSlotId(), List.of())));
        }
        List<AssetRow> filtered = all.stream()
                .filter(row -> filter.matches(row))
                .toList();
        return new Assets(
                filtered,
                summarizeHeld(filtered),
                summarizeHeld(all),
                now);
    }

    /**
     * 수량이 0인 자산은 시세와 상관없이 0원이다. 다 판 종목은 시세를 더 받지 않으므로(갱신 대상 아님),
     * 그 종목의 오래된·없는 시세가 합계를 "오래됨"·"계산 불가"로 만들지 않게 뺀다.
     */
    private static Summary summarizeHeld(List<AssetRow> rows) {
        return AssetValuation.summarize(rows.stream()
                .filter(row -> row.holding().quantity().signum() != 0)
                .map(AssetRow::valuation)
                .toList());
    }
}
