package com.kharmine.mcp.authoring;

import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.marketdata.MarketDataRequestService;
import com.kharmine.common.application.marketdata.MarketDataRequestService.InstrumentQuote;
import com.kharmine.common.application.marketdata.MarketDataRequestService.Scope;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioService.SlotShare;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.portfolio.WeightedPurchase;
import com.kharmine.common.domain.portfolio.WeightedPurchase.Line;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * AI 앱이 새 가상 계좌와 포트폴리오를 만든다 (SPEC 11.1, ADR 0031).
 * 시세 제공자를 부르지 않는다. 필요한 가격이 없으면 갱신을 접수하고, 부른 쪽이 잠시 뒤 다시 시도한다.
 */
@Service
public class AiAuthoringService {

    /** 한 번에 비중으로 살 수 있는 종목 수. 종목 하나 갱신의 분당 한도(20)와 같다. */
    public static final int MAX_WEIGHTED_INSTRUMENTS = 20;
    public static final String NOTE = "AI 작성";
    private static final BigDecimal MAX_TOTAL_KRW = new BigDecimal("1000000000000000");
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    public record Holding(UUID instrumentId, BigDecimal quantity, BigDecimal averageCost) {
    }

    public record Cash(String currency, BigDecimal amount) {
    }

    public record Weight(TargetKey key, BigDecimal weightPct) {
    }

    /**
     * 만들 가상 계좌. {@code totalKrw}가 있으면 {@code weights}로 수량을 계산하고, 없으면 {@code holdings}·{@code cash}를
     * 그대로 적는다. {@code portfolioName}이 있으면 그 계좌 전체를 담은 포트폴리오도 만든다.
     */
    public record NewAccount(
            String name, List<Holding> holdings, List<Cash> cash, BigDecimal totalKrw, List<Weight> weights,
            String portfolioName, String portfolioDescription) {
    }

    /** @param mockPrices 수량 계산에 모의 시세를 썼으면 true. 다시 보낸 요청이면 알 수 없어 false */
    public record Created(UUID resourceId, boolean replayed, boolean mockPrices) {
    }

    /** 아직 받지 못한 가격이 있다. 갱신을 접수했으니 잠시 뒤 같은 요청을 다시 보내면 된다. */
    public static final class PricesPendingException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final transient List<UUID> instrumentIds;

        PricesPendingException(List<UUID> instrumentIds) {
            super("prices pending");
            this.instrumentIds = List.copyOf(instrumentIds);
        }
    }

    private record Purchase(List<Holding> holdings, List<Cash> cash, boolean mockPrices) {
    }

    private final LedgerStore store;
    private final AssetAccountService accounts;
    private final LedgerService ledger;
    private final PortfolioService portfolios;
    private final MarketDataRequestService marketData;
    private final MarketDataStore quotes;
    private final Idempotency idempotency;
    private final TransactionTemplate tx;
    private final Clock clock;

    public AiAuthoringService(
            LedgerStore store, AssetAccountService accounts, LedgerService ledger, PortfolioService portfolios,
            MarketDataRequestService marketData, MarketDataStore quotes, Idempotency idempotency, TransactionTemplate tx,
            Clock clock) {
        this.store = store;
        this.accounts = accounts;
        this.ledger = ledger;
        this.portfolios = portfolios;
        this.marketData = marketData;
        this.quotes = quotes;
        this.idempotency = idempotency;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 새 가상 계좌(와 포트폴리오)를 만든다. 하나라도 실패하면 아무것도 남지 않고, 같은 요청 키는 한 번만 만든다.
     *
     * @return 자원 ID는 포트폴리오를 만들었으면 포트폴리오, 아니면 계좌
     * @throws PricesPendingException 비중을 수량으로 바꿀 가격이 아직 없다
     */
    public Created createAccount(UUID ownerUserId, NewAccount input, String requestKey, String requestHash) {
        return requestingPrices(ownerUserId, () -> tx.execute(status -> {
            boolean[] mock = {false};
            Idempotency.Outcome outcome = idempotency.once(
                    ownerUserId, "MCP", "create_virtual_account", requestKey, requestHash, () -> {
                        List<Holding> holdings = input.holdings();
                        List<Cash> cash = input.cash();
                        if (input.totalKrw() != null) {
                            Purchase purchase = purchase(input.totalKrw(), input.weights());
                            holdings = purchase.holdings();
                            cash = purchase.cash();
                            mock[0] = purchase.mockPrices();
                        }
                        return write(ownerUserId, input.name(), holdings, cash, input.portfolioName(),
                                input.portfolioDescription());
                    });
            return new Created(outcome.resourceId(), outcome.replayed(), mock[0]);
        }));
    }

    /** {@code action}이 가격이 없어 끝나면 갱신을 접수하고 그 예외를 그대로 던진다. 트랜잭션 밖에서 부른다. */
    public <T> T requestingPrices(UUID ownerUserId, Supplier<T> action) {
        try {
            return action.get();
        } catch (PricesPendingException e) {
            // 하던 일은 모두 되돌려졌다. 갱신 접수는 그 밖에서 따로 저장한다.
            requestPrices(ownerUserId, e.instrumentIds);
            throw e;
        }
    }

    /**
     * 저장된 최신 가격. {@link #requestingPrices} 안에서 부른다.
     *
     * @throws PricesPendingException 최신 가격이 없다
     */
    public Quote currentPrice(UUID instrumentId) {
        InstrumentQuote found = marketData.quote(requireInstrument(instrumentId).id());
        if (found.freshness() != Freshness.FRESH) {
            throw new PricesPendingException(List.of(instrumentId));
        }
        return found.quote();
    }

    /** 배정 없이 빈 포트폴리오를 만든다. */
    public Created createPortfolio(
            UUID ownerUserId, String name, String description, String requestKey, String requestHash) {
        Idempotency.Outcome outcome = idempotency.once(
                ownerUserId, "MCP", "create_portfolio", requestKey, requestHash,
                () -> portfolios.create(ownerUserId, name, description).id());
        return new Created(outcome.resourceId(), outcome.replayed(), false);
    }

    private UUID write(
            UUID ownerUserId, String name, List<Holding> holdings, List<Cash> cash, String portfolioName,
            String portfolioDescription) {
        int count = holdings.size() + cash.size();
        if (count > PortfolioService.MAX_SLOTS_PER_REQUEST || (portfolioName != null && count == 0)) {
            throw invalid("holdings", "보유와 현금은 1~" + PortfolioService.MAX_SLOTS_PER_REQUEST + "개여야 합니다.");
        }
        Set<Object> seen = new HashSet<>();
        holdings.forEach(holding -> requireOnce(seen, holding.instrumentId()));
        cash.forEach(item -> requireOnce(seen, item.currency()));

        LocalDate today = LocalDate.now(clock.withZone(SERVICE_ZONE));
        UUID accountId = accounts.create(ownerUserId, name, null, NOTE, null, AssetAccountKind.VIRTUAL).id();
        for (Holding holding : holdings) {
            InstrumentRow instrument = requireInstrument(holding.instrumentId());
            ledger.record(ownerUserId, new TransactionInput(accountId, new LedgerLine(
                    EntryType.OPENING_POSITION, today, instrument.id(), instrument.currency(), holding.quantity(),
                    holding.averageCost(), null, null, null, false, null, NOTE), null));
        }
        for (Cash item : cash) {
            ledger.record(ownerUserId, new TransactionInput(accountId, new LedgerLine(
                    EntryType.CASH_IN, today, null, item.currency(), null, null, null, null, item.amount(), false,
                    null, NOTE), null));
        }
        if (portfolioName == null) {
            return accountId;
        }
        UUID portfolioId = portfolios.create(ownerUserId, portfolioName, portfolioDescription).id();
        portfolios.allocate(ownerUserId, portfolioId, store.slotsOfAccount(accountId).stream()
                .map(slot -> new SlotShare(slot.assetSlotId(), null))
                .toList());
        return portfolioId;
    }

    /**
     * 총액과 비중을 저장된 현재가로 수량으로 바꾼다. 최신 가격이 없으면 {@link PricesPendingException}.
     * 원화 비중과 자투리는 원화 현금으로 남는다.
     */
    private Purchase purchase(BigDecimal totalKrw, List<Weight> weights) {
        if (totalKrw == null || totalKrw.signum() <= 0 || totalKrw.compareTo(MAX_TOTAL_KRW) > 0) {
            throw invalid("totalKrw", "총액은 0보다 큰 원화 금액이어야 합니다.");
        }
        PlanTargets.requirePublishable(
                weights.stream().map(item -> new PlanTargets.Target(item.key(), item.weightPct(), null)).toList(),
                PlanTargets.DEFAULT_TOLERANCE_PP);
        List<Weight> bought = weights.stream()
                .filter(item -> item.weightPct().signum() > 0)
                .filter(item -> !TargetKey.cash(AssetValuation.BASE_CURRENCY).equals(item.key()))
                .toList();
        if (bought.stream().filter(item -> item.key().kind() == SlotKind.SECURITY).count() > MAX_WEIGHTED_INSTRUMENTS) {
            throw invalid("weights", "비중으로 살 수 있는 종목은 한 번에 " + MAX_WEIGHTED_INSTRUMENTS + "개까지입니다.");
        }

        List<Line> lines = new ArrayList<>();
        List<InstrumentRow> instruments = new ArrayList<>();
        Set<String> pending = new LinkedHashSet<>();
        List<UUID> toRefresh = new ArrayList<>();
        boolean mock = false;
        for (Weight item : bought) {
            boolean security = item.key().kind() == SlotKind.SECURITY;
            InstrumentRow instrument = security ? requireInstrument(item.key().instrumentId()) : null;
            instruments.add(instrument);
            String currency = security ? instrument.currency() : item.key().currency();
            Quote price = null;
            boolean ready = true;
            if (security) {
                InstrumentQuote found = marketData.quote(instrument.id());
                price = found.quote();
                ready = found.freshness() == Freshness.FRESH;
            }
            Quote fx = null;
            if (!AssetValuation.BASE_CURRENCY.equals(currency)) {
                fx = quotes.fxQuotes(Set.of(currency)).get(currency);
                ready &= AssetValuation.fxFreshness(fx, clock.instant()) == Freshness.FRESH;
            }
            if (!ready) {
                pending.add(security ? instrument.symbol() : currency);
                if (security) {
                    toRefresh.add(instrument.id());
                }
                continue;
            }
            mock |= (price != null && price.source() == PriceSource.MOCK) || (fx != null && fx.source() == PriceSource.MOCK);
            BigDecimal rate = fx == null ? BigDecimal.ONE : fx.value();
            lines.add(security
                    ? Line.security(item.key(), item.weightPct(), price.value(), rate, instrument.fractionalAllowed())
                    : Line.foreignCash(item.key(), item.weightPct(), rate));
        }
        if (!pending.isEmpty()) {
            if (toRefresh.isEmpty()) {
                // 환율은 그 통화의 종목과 함께만 받는다.
                throw invalid("weights", String.join(", ", pending)
                        + " 환율을 아직 받지 못했습니다. 그 통화의 종목을 함께 담거나 원화로 두세요.");
            }
            throw new PricesPendingException(toRefresh);
        }

        WeightedPurchase.Result result = WeightedPurchase.of(totalKrw, lines);
        List<Holding> holdings = new ArrayList<>();
        List<Cash> cash = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            BigDecimal quantity = result.quantities().get(i);
            Line line = lines.get(i);
            if (quantity.signum() == 0) {
                String label = instruments.get(i) == null ? line.key().currency() : instruments.get(i).symbol();
                throw invalid("weights", label + "은(는) 이 금액과 비중으로 1주도 살 수 없습니다. 총액이나 비중을 늘려 주세요.");
            }
            if (line.key().kind() == SlotKind.SECURITY) {
                holdings.add(new Holding(line.key().instrumentId(), quantity, line.price()));
            } else {
                cash.add(new Cash(line.key().currency(), quantity));
            }
        }
        if (result.remainingKrw().signum() > 0) {
            cash.add(new Cash(AssetValuation.BASE_CURRENCY, result.remainingKrw()));
        }
        return new Purchase(List.copyOf(holdings), List.copyOf(cash), mock);
    }

    private void requestPrices(UUID ownerUserId, List<UUID> instrumentIds) {
        for (UUID instrumentId : instrumentIds) {
            try {
                marketData.requestRefresh(ownerUserId, Scope.INSTRUMENT, instrumentId, TriggerSource.PAGE_OPEN);
            } catch (DomainException e) {
                if (e.code() != ErrorCode.RATE_LIMITED) {
                    throw e;
                }
                // 이미 접수한 요청이 처리될 때까지 기다리면 된다.
                return;
            }
        }
    }

    public InstrumentRow requireInstrument(UUID instrumentId) {
        return store.findInstrument(instrumentId)
                .orElseThrow(() -> invalid("instrumentId", "종목을 찾을 수 없습니다. search_instruments로 찾은 ID를 써 주세요."));
    }

    private static void requireOnce(Set<Object> seen, Object key) {
        if (key == null || !seen.add(key)) {
            throw invalid("holdings", "같은 자산을 두 번 넣을 수 없습니다.");
        }
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
