package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.SnapshotStore.AllocatedHolding;
import com.kharmine.common.application.portfolio.SnapshotStore.InputReference;
import com.kharmine.common.application.portfolio.SnapshotStore.NewSnapshot;
import com.kharmine.common.application.portfolio.SnapshotStore.QuoteRef;
import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.ledger.LedgerMath;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.PortfolioReturns;
import com.kharmine.common.domain.portfolio.PortfolioValuation;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Holding;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Result;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.Position;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import com.kharmine.common.domain.valuation.AssetValuation.ValuedPosition;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 포트폴리오 평가 (SPEC 9장, ARCH 12.4). 저장된 배정·원장·계획·가격·환율만 읽는다. 제공자를 부르지 않는다(D-14).
 *
 * <ul>
 *   <li>{@link #prepare}는 입력을 고정하고 계산한다. 같은 입력이면 같은 결과·같은 입력 해시가 나온다.</li>
 *   <li>{@link #store}는 결과를 불변 스냅샷으로 저장하고, 지금 포인터보다 오래된 입력이 아닐 때만 포인터를 옮긴다.</li>
 *   <li>{@link #recalculateAt}은 과거 시점을 그때의 원장·계획·배정·가격으로 다시 계산한다. 현재 가격으로 대신하지 않고,
 *       포인터를 옮기지 않는다.</li>
 * </ul>
 */
@Service
public class PortfolioEvaluator {

    /** 계산 방식이 바뀌면 올린다. 같은 입력이어도 다른 스냅샷이 된다. */
    public static final String CALCULATION_VERSION = "portfolio-valuation/1";

    /** 배정된 슬롯 하나의 평가. */
    public record HoldingValue(AllocatedHolding holding, Quote price, Quote fx, ValuedPosition valuation, boolean excluded) {
    }

    /** 담은 단가 대비 수익률. 보여 줄 때만 계산하고 스냅샷에는 저장하지 않는다 (ADR 0024). */
    public static PortfolioReturns.Result returnsOf(List<HoldingValue> holdings) {
        return PortfolioReturns.evaluate(holdings.stream()
                .filter(value -> value.holding().kind() == SlotKind.SECURITY)
                .map(value -> new PortfolioReturns.Lot(
                        TargetKey.security(value.holding().instrumentId()), value.holding().quantity(),
                        value.holding().averageCost(), value.price() == null ? null : value.price().value(),
                        AssetValuation.BASE_CURRENCY.equals(value.holding().currency())
                                ? BigDecimal.ONE
                                : value.fx() == null ? null : value.fx().value(),
                        value.excluded()))
                .toList());
    }

    /** 같은 종목·통화를 계좌 구분 없이 합친 수량. */
    public static Map<TargetKey, BigDecimal> quantitiesOf(List<HoldingValue> holdings) {
        Map<TargetKey, BigDecimal> quantities = new HashMap<>();
        for (HoldingValue value : holdings) {
            TargetKey key = value.holding().kind() == SlotKind.SECURITY
                    ? TargetKey.security(value.holding().instrumentId())
                    : TargetKey.cash(value.holding().currency());
            quantities.merge(key, value.holding().quantity(), BigDecimal::add);
        }
        return quantities;
    }

    public record Evaluation(
            UUID portfolioId,
            Instant valuationAt,
            PlanVersionRow plan,
            List<Target> targets,
            List<HoldingValue> holdings,
            Result result,
            String inputHash,
            long generation,
            Instant priceAsOfMin,
            Instant priceAsOfMax,
            List<InputReference> references) {
    }

    private final PortfolioStore portfolios;
    private final SnapshotStore snapshots;
    private final LedgerStore ledger;
    private final Ids ids;
    private final Clock clock;

    public PortfolioEvaluator(
            PortfolioStore portfolios, SnapshotStore snapshots, LedgerStore ledger, Ids ids, Clock clock) {
        this.portfolios = portfolios;
        this.snapshots = snapshots;
        this.ledger = ledger;
        this.ids = ids;
        this.clock = clock;
    }

    /** 지금 저장된 입력으로 계산한다(저장하지 않는다). */
    @Transactional(readOnly = true)
    public Evaluation prepare(PortfolioRow portfolio) {
        Instant now = clock.instant();
        PlanVersionRow plan = portfolio.currentPlanVersionId() == null
                ? null
                : portfolios.findPlanVersionById(portfolio.currentPlanVersionId()).orElseThrow();
        List<AllocatedHolding> holdings = snapshots.currentHoldings(portfolio.id());
        Set<UUID> instruments = instrumentsOf(holdings);
        Set<String> currencies = foreignCurrenciesOf(holdings);
        return evaluate(
                portfolio, now, plan, holdings, snapshots.currentPrices(instruments),
                snapshots.currentFxRates(currencies), snapshots.unsupportedInstruments(instruments));
    }

    /** worker가 부른다: 지금 입력으로 계산해 저장하고 포인터를 옮긴다. */
    @Transactional
    public Optional<UUID> recalculate(UUID portfolioId) {
        Optional<PortfolioRow> portfolio = lockForSystem(portfolioId);
        if (portfolio.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(store(prepare(portfolio.get())));
    }

    /**
     * 검증 전용 실행(dry-run): 지금 입력으로 계산만 하고 저장·포인터 이동은 하지 않는다(가격·평가·후속 요청 불변).
     *
     * @return 계산했으면 true, 포트폴리오가 없으면 false
     */
    @Transactional
    public boolean verify(UUID portfolioId) {
        return lockForSystem(portfolioId).map(this::prepare).isPresent();
    }

    /** 탈퇴한 사용자의 뼈대 포트폴리오에는 새 평가를 만들지 않는다(삭제 전에 쌓인 재계산 작업이 뒤늦게 돌 때). */
    private Optional<PortfolioRow> lockForSystem(UUID portfolioId) {
        return portfolios.lockPortfolioById(portfolioId)
                .filter(portfolio -> !portfolios.ownerWithdrawn(portfolio.ownerUserId()));
    }

    /** 운영자 수동 실행: 지정 시각의 저장된 입력으로 다시 계산한다. 주인은 포트폴리오에서 읽는다. */
    @Transactional
    public Optional<UUID> recalculateAtAsSystem(UUID portfolioId, Instant at) {
        Optional<PortfolioRow> portfolio = lockForSystem(portfolioId);
        return portfolio.map(row -> recalculateAt(portfolioId, row.ownerUserId(), at));
    }

    /**
     * 계산 결과를 저장한다. 같은 입력의 스냅샷이 이미 있으면 그것을 쓴다.
     * 포인터는 지금 가리키는 스냅샷보다 입력이 새롭거나 같을 때만 옮긴다(INV-10).
     */
    @Transactional
    public UUID store(Evaluation evaluation) {
        UUID snapshotId = snapshots.saveSnapshot(toSnapshot(evaluation), clock.instant());
        snapshots.advanceCurrentSnapshot(evaluation.portfolioId(), snapshotId, evaluation.generation());
        return snapshotId;
    }

    /**
     * 과거 시점 재계산. 그때의 계획·배정·원장·가격이 모두 있어야 한다.
     *
     * @throws DomainException HISTORICAL_INPUT_UNAVAILABLE 자료가 모자라면
     */
    @Transactional
    public UUID recalculateAt(UUID portfolioId, UUID ownerUserId, Instant at) {
        PortfolioRow portfolio = portfolios.findPortfolio(portfolioId, ownerUserId)
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
        if (at.isAfter(clock.instant()) || at.isBefore(portfolio.createdAt())) {
            throw historicalUnavailable("portfolio");
        }
        PlanVersionRow plan = portfolios.planEffectiveAt(portfolioId, at).orElse(null);

        List<AllocatedHolding> holdings = new ArrayList<>();
        Map<UUID, List<LedgerLine>> linesByAccount = new HashMap<>();
        for (AllocatedHolding slot : snapshots.slotsAllocatedAt(portfolioId, at)) {
            List<LedgerLine> lines =
                    linesByAccount.computeIfAbsent(slot.accountId(), account -> ledger.linesAt(account, at));
            BigDecimal quantity = slot.kind() == SlotKind.SECURITY
                    ? LedgerMath.foldSecurity(lines.stream()
                                    .filter(line -> slot.instrumentId().equals(line.instrumentId()))
                                    .toList())
                            .quantity()
                    : LedgerMath.foldCash(lines.stream()
                                    .filter(line -> slot.currency().equals(line.currency()))
                                    .toList())
                            .amount();
            holdings.add(slot.ofHolding(quantity));
        }
        Set<UUID> instruments = instrumentsOf(holdings);
        Set<String> currencies = foreignCurrenciesOf(holdings);
        Map<UUID, QuoteRef> prices = snapshots.pricesAt(instruments, at);
        Map<String, QuoteRef> rates = snapshots.fxRatesAt(currencies, at);
        Set<UUID> unsupported = snapshots.unsupportedInstruments(instruments);
        // 그때의 가격이 없으면 지금 가격으로 대신하지 않고 계산을 거절한다.
        for (AllocatedHolding holding : holdings) {
            boolean priced = holding.kind() != SlotKind.SECURITY
                    || unsupported.contains(holding.instrumentId())
                    || prices.containsKey(holding.instrumentId());
            boolean converted = AssetValuation.BASE_CURRENCY.equals(holding.currency())
                    || rates.containsKey(holding.currency());
            if (!priced) {
                throw historicalUnavailable("price");
            }
            if (!converted) {
                throw historicalUnavailable("fx");
            }
        }
        Evaluation evaluation = evaluate(portfolio, at, plan, holdings, prices, rates, unsupported);
        // 과거 결과는 현재 포인터를 건드리지 않는다.
        return snapshots.saveSnapshot(toSnapshot(evaluation), clock.instant());
    }

    private Evaluation evaluate(
            PortfolioRow portfolio,
            Instant valuationAt,
            PlanVersionRow plan,
            List<AllocatedHolding> holdings,
            Map<UUID, QuoteRef> prices,
            Map<String, QuoteRef> rates,
            Set<UUID> unsupported) {
        List<Target> targets = plan == null ? null : portfolios.targetsOf(plan.id());

        List<HoldingValue> values = new ArrayList<>();
        List<Holding> inputs = new ArrayList<>();
        List<InputReference> references = new ArrayList<>();
        Map<UUID, Long> accountGenerations = new TreeMap<>();
        Map<UUID, QuoteRef> usedPrices = new TreeMap<>();
        Map<String, QuoteRef> usedRates = new TreeMap<>();
        Set<UUID> excludedInstruments = new TreeSet<>();
        StringBuilder canonical = new StringBuilder(CALCULATION_VERSION)
                .append("|plan=").append(plan == null ? "-" : plan.id());

        List<AllocatedHolding> ordered = holdings.stream()
                .sorted(Comparator.comparing(AllocatedHolding::assetSlotId))
                .toList();
        for (AllocatedHolding holding : ordered) {
            boolean security = holding.kind() == SlotKind.SECURITY;
            boolean excluded = security && unsupported.contains(holding.instrumentId());
            QuoteRef price = security && !excluded ? prices.get(holding.instrumentId()) : null;
            QuoteRef fx = AssetValuation.BASE_CURRENCY.equals(holding.currency())
                    ? null
                    : rates.get(holding.currency());
            ValuedPosition valued = AssetValuation.value(
                    new Position(
                            holding.assetSlotId(), holding.kind(), holding.currency(), holding.quantity(),
                            price == null ? null : price.quote(), fx == null ? null : fx.quote()),
                    valuationAt);
            TargetKey key = security ? TargetKey.security(holding.instrumentId()) : TargetKey.cash(holding.currency());
            values.add(new HoldingValue(
                    holding, price == null ? null : price.quote(), fx == null ? null : fx.quote(), valued, excluded));
            inputs.add(new Holding(holding.assetSlotId(), key, valued, excluded));

            canonical.append("|slot=").append(holding.assetSlotId()).append(':')
                    .append(holding.allocationId()).append(':')
                    .append(holding.quantity().stripTrailingZeros().toPlainString());
            references.add(new InputReference("ALLOCATION", holding.allocationId(), null, null));
            references.add(new InputReference("ASSET_SLOT", holding.assetSlotId(), null, null));
            accountGenerations.put(holding.accountId(), holding.accountLedgerGeneration());
            if (excluded) {
                excludedInstruments.add(holding.instrumentId());
            } else {
                if (price != null) {
                    usedPrices.put(holding.instrumentId(), price);
                }
                if (fx != null) {
                    usedRates.put(holding.currency(), fx);
                }
            }
        }

        long inputsGeneration = 0;
        Instant asOfMin = null;
        Instant asOfMax = null;
        for (Map.Entry<UUID, Long> account : accountGenerations.entrySet()) {
            references.add(new InputReference("ACCOUNT", account.getKey(), null, account.getValue()));
            inputsGeneration += account.getValue();
        }
        for (Map.Entry<UUID, QuoteRef> price : usedPrices.entrySet()) {
            QuoteRef ref = price.getValue();
            canonical.append("|price=").append(price.getKey()).append(':').append(ref.snapshotId());
            references.add(new InputReference("PRICE_SNAPSHOT", ref.snapshotId(), ref.quote().asOf(), ref.generation()));
            inputsGeneration += ref.generation();
            asOfMin = earlier(asOfMin, ref.quote().asOf());
            asOfMax = later(asOfMax, ref.quote().asOf());
        }
        for (Map.Entry<String, QuoteRef> rate : usedRates.entrySet()) {
            QuoteRef ref = rate.getValue();
            canonical.append("|fx=").append(rate.getKey()).append(':').append(ref.snapshotId());
            references.add(new InputReference("FX_SNAPSHOT", ref.snapshotId(), ref.quote().asOf(), ref.generation()));
            inputsGeneration += ref.generation();
            asOfMin = earlier(asOfMin, ref.quote().asOf());
            asOfMax = later(asOfMax, ref.quote().asOf());
        }
        for (UUID instrument : excludedInstruments) {
            canonical.append("|excluded=").append(instrument);
        }
        if (plan != null) {
            references.add(new InputReference("PLAN_VERSION", plan.id(), plan.effectiveFrom(), (long) plan.versionNo()));
        }

        Result result = PortfolioValuation.evaluate(
                inputs, targets, plan == null ? null : plan.defaultTolerancePp());
        // 배정·계획이 바뀌면 state_generation이 오른다. 같은 state 안에서는 계좌·가격 generation의 합이 줄지 않는다.
        long generation = (portfolio.stateGeneration() << 32) | Math.min(inputsGeneration, 0xFFFF_FFFFL);
        return new Evaluation(
                portfolio.id(), valuationAt, plan, targets, List.copyOf(values), result,
                ReportObjects.sha256(canonical.toString()), generation, asOfMin, asOfMax, List.copyOf(references));
    }

    private NewSnapshot toSnapshot(Evaluation evaluation) {
        Result result = evaluation.result();
        return new NewSnapshot(
                ids.next(),
                evaluation.portfolioId(),
                evaluation.valuationAt(),
                evaluation.plan() == null ? null : evaluation.plan().id(),
                evaluation.inputHash(),
                CALCULATION_VERSION,
                evaluation.generation(),
                result.totalValueKrw(),
                result.knownValueKrw(),
                result.status(),
                result.freshness(),
                result.priceSource(),
                evaluation.priceAsOfMin(),
                evaluation.priceAsOfMax(),
                result.unknownAssetSlotIds(),
                result.excludedAssetSlotIds(),
                result.items(),
                evaluation.references());
    }

    private static Set<UUID> instrumentsOf(List<AllocatedHolding> holdings) {
        Set<UUID> instruments = new TreeSet<>();
        for (AllocatedHolding holding : holdings) {
            if (holding.instrumentId() != null) {
                instruments.add(holding.instrumentId());
            }
        }
        return instruments;
    }

    private static Set<String> foreignCurrenciesOf(List<AllocatedHolding> holdings) {
        Set<String> currencies = new TreeSet<>();
        for (AllocatedHolding holding : holdings) {
            if (!AssetValuation.BASE_CURRENCY.equals(holding.currency())) {
                currencies.add(holding.currency());
            }
        }
        return currencies;
    }

    private static Instant earlier(Instant a, Instant b) {
        return a == null || b.isBefore(a) ? b : a;
    }

    private static Instant later(Instant a, Instant b) {
        return a == null || b.isAfter(a) ? b : a;
    }

    private static DomainException historicalUnavailable(String missing) {
        return new DomainException(
                ErrorCode.HISTORICAL_INPUT_UNAVAILABLE,
                "그 시점의 자료가 없어 다시 계산할 수 없습니다.",
                Map.of("missing", missing));
    }
}
