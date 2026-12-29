package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.portfolio.PortfolioStore.AllocationRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.SlotAllocation;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.LedgerMath;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 나눠 배정한 몫을 거래와 맞춘다 (SPEC 7장, ADR 0022).
 *
 * <p>나눠 배정한 합계는 보유를 넘지 않는다(INV-03). 거래로 보유가 줄어 합계보다 적어지면 어느 포트폴리오의 몫을
 * 줄일지 사용자가 고른 만큼 줄이고, 고르지 않았으면 거래를 거부한다. 전량 배정은 보유를 그대로 따라가므로 대상이 아니다.
 */
@Service
public class AllocationShares {

    /** 사용자가 고른 것: 이 배정에서 이만큼 줄인다. */
    public record Reduction(UUID allocationId, BigDecimal quantity) {
    }

    /**
     * 거래가 줄이는 자산 하나에 나눠 배정된 몫.
     *
     * @param unallocated 거래 전의 미배정 수량
     * @param decrease 거래로 줄어드는 수량
     * @param remainingReduction 고른 것을 빼고도 더 줄여야 하는 수량. 0이면 저장할 수 있다
     */
    public record Impact(
            UUID assetSlotId, SlotKind kind, BigDecimal unallocated, BigDecimal decrease, BigDecimal remainingReduction,
            List<SlotAllocation> allocations) {
    }

    private final PortfolioStore store;
    private final RecalculationRequests recalculations;
    private final Ids ids;
    private final Clock clock;

    public AllocationShares(PortfolioStore store, RecalculationRequests recalculations, Ids ids, Clock clock) {
        this.store = store;
        this.recalculations = recalculations;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * 산 수량(입금이면 금액)을 담을 포트폴리오.
     *
     * @param quantity 담은 뒤 이 포트폴리오의 몫. null이면 지금 몫에 산 수량을 더한다
     * @param restAccountId 산 계좌가 아닌 이 계좌의 같은 종목에서 나머지(quantity − 산 수량)를 담는다. 산 계좌만 쓰면 null (ADR 0026)
     * @param fixWholeAllocation 그 자산이 다른 포트폴리오에 전량 배정돼 있으면, 그 배정을 사기 전 수량으로 고정하는 데 동의했는지
     */
    public record Destination(
            UUID portfolioId, BigDecimal quantity, UUID restAccountId, boolean fixWholeAllocation) {
    }

    /**
     * 늘어난 자산.
     *
     * @param before 늘기 전 보유 수량
     * @param costBefore 늘기 전 자산의 평균 단가. 모르면 null
     * @param quantity 늘어난 수량
     * @param unitPrice 늘어난 몫의 단가. 현금이거나 모르면 null
     */
    public record Acquisition(BigDecimal before, BigDecimal costBefore, BigDecimal quantity, BigDecimal unitPrice) {
    }

    /** 거래를 기록하기 전에 부른다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public BigDecimal averageCostOf(UUID assetSlotId) {
        return store.holdingAverageCost(assetSlotId).orElse(null);
    }

    /** 전량 배정은 산 수량이 저절로 들어오므로, 담은 단가에 산 단가를 섞는다 (ADR 0024). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void addCostToWhole(UUID assetSlotId, Acquisition bought) {
        store.activeAllocationsOfSlot(assetSlotId).stream()
                .filter(row -> row.quantity() == null)
                .forEach(row -> addCost(row, bought));
    }

    private void addCost(AllocationRow whole, Acquisition bought) {
        store.updateAllocationCost(whole.id(), LedgerMath.mixCost(
                bought.before(), whole.averageCost(), bought.quantity(), bought.unitPrice()));
    }

    /**
     * 매수·최초 보유의 수량이나 단가를 정정·삭제하면, 어느 몫의 단가였는지 알 수 없다. 자산의 평균 단가로 다시 맞춘다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void resetCost(UUID assetSlotId) {
        BigDecimal averageCost = averageCostOf(assetSlotId);
        store.activeAllocationsOfSlot(assetSlotId)
                .forEach(row -> store.updateAllocationCost(row.id(), averageCost));
    }

    /** 산 수량을 담기 전에 부른다. 이 자산이 배정된 포트폴리오와 담을 포트폴리오를 한꺼번에 ID 순서로 잠근다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForPurchase(UUID ownerUserId, Collection<UUID> assetSlotIds, UUID portfolioId) {
        Set<UUID> portfolioIds = new TreeSet<>(Set.of(portfolioId));
        for (SlotAllocation row : store.activeAllocationsOfOwner(ownerUserId)) {
            if (assetSlotIds.contains(row.assetSlotId())) {
                portfolioIds.add(row.portfolioId());
            }
        }
        for (UUID id : portfolioIds) {
            PortfolioRow portfolio = store.lockPortfolio(id, ownerUserId).orElseThrow(() -> new DomainException(
                    ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
            if (id.equals(portfolioId)) {
                PortfolioService.requireNotArchived(portfolio);
            }
        }
    }

    /**
     * 산 수량을 그 포트폴리오의 몫에 더한다 (ADR 0023). 매수와 같은 트랜잭션에서, 매수를 기록한 뒤에 부른다.
     * 다른 포트폴리오에 전량 배정된 자산이면 동의 없이 바꾸지 않는다(409 ALLOCATION_CONFLICT).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void addPurchase(
            UUID ownerUserId, UUID assetSlotId, Acquisition acquisition, Destination destination) {
        BigDecimal before = acquisition.before();
        BigDecimal bought = acquisition.quantity();
        List<AllocationRow> active = store.activeAllocationsOfSlot(assetSlotId);
        AllocationRow whole = active.stream().filter(row -> row.quantity() == null).findFirst().orElse(null);
        if (whole != null && whole.portfolioId().equals(destination.portfolioId())) {
            addCost(whole, acquisition); // 전량 배정이라 산 수량은 이미 들어 있다.
            return;
        }
        AccountKinds.requireSame(store, destination.portfolioId(), store.findSlot(assetSlotId, ownerUserId).orElseThrow());
        Instant now = clock.instant();
        Set<UUID> changed = new TreeSet<>(Set.of(destination.portfolioId()));
        if (whole != null) {
            if (!destination.fixWholeAllocation()) {
                String name = store.findPortfolio(whole.portfolioId(), ownerUserId).orElseThrow().name();
                throw new DomainException(
                        ErrorCode.ALLOCATION_CONFLICT,
                        "이 자산은 '" + name + "'에 전량 배정돼 있습니다. 그 배정을 지금 수량으로 고정해야 새로 추가한 만큼 담을 수 있습니다.",
                        Map.of("assetSlotId", assetSlotId.toString(), "allocationId", whole.id().toString(),
                                "portfolioId", whole.portfolioId().toString()));
            }
            store.endAllocation(whole.id(), whole.version(), now);
            if (before.signum() > 0) {
                store.insertAllocation(ids.next(), ownerUserId, whole.portfolioId(), assetSlotId, before, whole.averageCost(), now);
            }
            changed.add(whole.portfolioId());
        }
        BigDecimal mine = BigDecimal.ZERO;
        BigDecimal myCost = null;
        BigDecimal others = whole == null ? BigDecimal.ZERO : before;
        for (AllocationRow row : active) {
            if (row.quantity() == null) {
                continue;
            }
            if (row.portfolioId().equals(destination.portfolioId())) {
                store.endAllocation(row.id(), row.version(), now);
                mine = row.quantity();
                myCost = row.averageCost();
            } else {
                others = others.add(row.quantity());
            }
        }
        BigDecimal quantity = destination.quantity() == null ? mine.add(bought) : destination.quantity();
        if (quantity.signum() <= 0 || quantity.stripTrailingZeros().scale() > DecimalPolicy.AMOUNT_SCALE) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "배정할 수량은 0보다 크고 소수점 아래 10자리까지여야 합니다.",
                    Map.of("field", "portfolioQuantity"));
        }
        BigDecimal available = before.add(bought).subtract(others);
        if (quantity.compareTo(available) > 0) {
            throw new DomainException(
                    ErrorCode.ALLOCATION_EXCEEDED, "추가한 뒤에도 배정할 수량이 모자랍니다. 목록을 다시 확인해 주세요.",
                    Map.of("assetSlotId", assetSlotId.toString(), "available", available.toPlainString(),
                            "shortfall", quantity.subtract(available).toPlainString()));
        }
        // 늘어난 몫은 산 것부터 산 단가로, 나머지는 원래 있던 것이라 사기 전 자산의 평균 단가로 담는다.
        BigDecimal added = quantity.subtract(mine).max(BigDecimal.ZERO);
        BigDecimal fromBought = added.min(bought);
        BigDecimal addedCost = LedgerMath.mixCost(
                fromBought, acquisition.unitPrice(), added.subtract(fromBought), acquisition.costBefore());
        store.insertAllocation(
                ids.next(), ownerUserId, destination.portfolioId(), assetSlotId, quantity,
                LedgerMath.mixCost(mine, myCost, added, addedCost), now);
        changed.forEach(store::bumpStateGeneration);
        recalculations.forPortfolios(changed, ownerUserId);
    }

    /**
     * 이 자산이 배정된 포트폴리오를 ID 순서로 잠근다. 거래는 배정 행을 만지기 전에 부른다.
     * 잠금 순서는 어디서나 계좌 → 포트폴리오(ID 순) → 배정이다(포트폴리오 보관·이동과 교착하지 않게).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockPortfolios(UUID ownerUserId, Collection<UUID> assetSlotIds) {
        Set<UUID> portfolioIds = new TreeSet<>();
        for (SlotAllocation row : store.activeAllocationsOfOwner(ownerUserId)) {
            if (assetSlotIds.contains(row.assetSlotId())) {
                portfolioIds.add(row.portfolioId());
            }
        }
        portfolioIds.forEach(id -> store.lockPortfolio(id, ownerUserId).orElseThrow());
    }

    /**
     * 거래 트랜잭션 안에서 부른다. 계좌 행과 {@link #lockPortfolios} 대상은 이미 잠겨 있다.
     *
     * @return 이 슬롯에 쓴 {@code reductions}의 배정 ID
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<UUID> afterChange(
            UUID ownerUserId, UUID assetSlotId, BigDecimal before, BigDecimal after, Collection<Reduction> reductions) {
        if (after.compareTo(before) >= 0) {
            return Set.of();
        }
        List<AllocationRow> partials = store.activeAllocationsOfSlot(assetSlotId).stream()
                .filter(row -> row.quantity() != null)
                .toList();
        BigDecimal total = sum(partials.stream().map(AllocationRow::quantity).toList());
        BigDecimal reduced = BigDecimal.ZERO;
        Set<UUID> used = new TreeSet<>();
        Set<UUID> emptied = new TreeSet<>();
        Instant now = clock.instant();
        for (Reduction reduction : reductions) {
            AllocationRow row = partials.stream()
                    .filter(partial -> partial.id().equals(reduction.allocationId()))
                    .findFirst()
                    .orElse(null);
            if (row == null) {
                continue;
            }
            if (reduction.quantity() == null || reduction.quantity().signum() <= 0
                    || reduction.quantity().stripTrailingZeros().scale() > DecimalPolicy.AMOUNT_SCALE
                    || reduction.quantity().compareTo(row.quantity()) > 0 || !used.add(row.id())) {
                throw invalid("배정에서 줄일 수량은 0보다 크고 배정한 수량 이하여야 합니다.");
            }
            reduced = reduced.add(reduction.quantity());
            store.endAllocation(row.id(), row.version(), now);
            BigDecimal left = row.quantity().subtract(reduction.quantity());
            if (left.signum() > 0) {
                store.insertAllocation(ids.next(), ownerUserId, row.portfolioId(), assetSlotId, left, row.averageCost(), now);
            } else {
                emptied.add(row.portfolioId());
            }
            store.bumpStateGeneration(row.portfolioId());
        }
        if (reduced.compareTo(before.subtract(after)) > 0) {
            throw invalid("이 거래로 줄어드는 수량보다 많이 줄일 수 없습니다.");
        }
        BigDecimal shortfall = total.subtract(reduced).subtract(after.max(BigDecimal.ZERO));
        if (!partials.isEmpty() && shortfall.signum() > 0) {
            throw new DomainException(
                    ErrorCode.ALLOCATION_EXCEEDED,
                    "포트폴리오에 나눠 배정한 수량보다 보유가 적어집니다. 배정을 먼저 줄여 주세요.",
                    Map.of("assetSlotId", assetSlotId.toString(), "shortfall", shortfall.toPlainString()));
        }
        // 몫이 남은 포트폴리오는 거래가 슬롯 기준으로 재계산을 요청한다. 배정이 끝난 곳만 따로 요청한다.
        recalculations.forPortfolios(emptied, ownerUserId);
        return used;
    }

    /** 저장하지 않고 알려 준다. 나눠 배정한 자산이 아니거나 줄지 않으면 null. */
    @Transactional(readOnly = true)
    public Impact preview(
            UUID ownerUserId, UUID assetSlotId, SlotKind kind, BigDecimal before, BigDecimal after,
            Collection<Reduction> reductions) {
        if (after.compareTo(before) >= 0) {
            return null;
        }
        List<SlotAllocation> partials = new ArrayList<>(store.activeAllocationsOfOwner(ownerUserId).stream()
                .filter(row -> row.assetSlotId().equals(assetSlotId) && row.quantity() != null)
                .toList());
        if (partials.isEmpty()) {
            return null;
        }
        BigDecimal total = sum(partials.stream().map(SlotAllocation::quantity).toList());
        BigDecimal reduced = BigDecimal.ZERO;
        for (SlotAllocation partial : partials) {
            for (Reduction reduction : reductions) {
                if (partial.allocationId().equals(reduction.allocationId()) && reduction.quantity() != null) {
                    reduced = reduced.add(reduction.quantity().max(BigDecimal.ZERO).min(partial.quantity()));
                }
            }
        }
        return new Impact(
                assetSlotId, kind, before.subtract(total).max(BigDecimal.ZERO), before.subtract(after),
                total.subtract(reduced).subtract(after.max(BigDecimal.ZERO)).max(BigDecimal.ZERO), partials);
    }

    static BigDecimal sum(Collection<BigDecimal> values) {
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static DomainException invalid(String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", "allocationReductions"));
    }
}
