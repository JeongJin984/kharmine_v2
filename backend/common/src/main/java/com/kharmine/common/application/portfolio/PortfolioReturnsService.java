package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.marketdata.DailyCloseStore;
import com.kharmine.common.application.marketdata.DailyCloseStore.Closes;
import com.kharmine.common.application.portfolio.ReturnsStore.AllocationSpan;
import com.kharmine.common.application.portfolio.ReturnsStore.TradeLine;
import com.kharmine.common.application.portfolio.SnapshotStore.QuoteRef;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerMath;
import com.kharmine.common.domain.marketdata.MarketClose;
import com.kharmine.common.domain.portfolio.OwnedSeries;
import com.kharmine.common.domain.portfolio.OwnedSeries.Holding;
import com.kharmine.common.domain.portfolio.ReturnSeries;
import com.kharmine.common.domain.portfolio.ReturnSeries.Bar;
import com.kharmine.common.domain.portfolio.ReturnSeries.Interval;
import com.kharmine.common.domain.portfolio.ReturnSeries.Point;
import com.kharmine.common.domain.portfolio.ReturnSeries.Position;
import com.kharmine.common.domain.valuation.AssetValuation.PriceSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 포트폴리오 수익률 그래프 (SPEC 9장, ADR 0041). 조회할 때 저장된 종가·배정 이력·원장으로 계산한다.
 * 제공자를 부르지 않고 결과를 저장하지 않는다.
 */
@Service
public class PortfolioReturnsService {

    public enum Range {
        ONE_MONTH,
        THREE_MONTHS,
        ONE_YEAR,
        ALL;

        LocalDate startBefore(LocalDate end) {
            return switch (this) {
                case ONE_MONTH -> end.minusMonths(1).plusDays(1);
                case THREE_MONTHS -> end.minusMonths(3).plusDays(1);
                case ONE_YEAR -> end.minusYears(1).plusDays(1);
                case ALL -> end.minusYears(MAX_YEARS);
            };
        }
    }

    /** 어느 시장의 종목으로 계산할지. 포트폴리오를 ETF처럼 보고 종합·국장·미장을 골라 본다. */
    public enum Market {
        /** 종합: 전 종목. 두 시장이 모두 끝난 전날까지. */
        ALL(null, Set.of(), "KRW"),
        /** 국장: 국내 종목만. */
        KR("XKRX", Set.of("XKRX"), "KRW"),
        /** 미장: 미국 종목만. */
        US("XNAS", Set.of("XNAS", "XNYS"), "USD");

        private final String closingMic;
        private final Set<String> mics;
        private final String profitCurrency;

        Market(String closingMic, Set<String> mics, String profitCurrency) {
            this.closingMic = closingMic;
            this.mics = mics;
            this.profitCurrency = profitCurrency;
        }

        /** 수익금의 통화: 종합·국장은 원화, 미장은 달러. */
        public String profitCurrency() {
            return profitCurrency;
        }

        boolean includes(AllocationSpan span) {
            return this == ALL || !span.cash() && mics.contains(span.venueMic());
        }

        LocalDate lastSettledDate(Instant now) {
            return closingMic == null ? MarketClose.lastSettledDate(now) : MarketClose.lastSettledDate(closingMic, now);
        }
    }

    /** 매수·매도는 종목과 수량, 입금·출금은 통화와 금액만 싣는다. */
    public record Event(
            EntryType type, LocalDate tradeDate, String symbol, String name, BigDecimal quantity, String currency,
            BigDecimal amount) {
    }

    public record PointView(Point point, List<Event> events, int moreEventCount) {
    }

    /** 매입가 기준 점(수익률·수익금). */
    public record OwnedPointView(OwnedSeries.Point point, List<Event> events, int moreEventCount) {
    }

    /** 자산 하나의 거래일까지의 누적 상태: 보유 수량, 평균 매입 단가, 이 포트폴리오 몫의 확정 손익. */
    private record Running(BigDecimal quantity, BigDecimal averageCost, BigDecimal realized) {
    }

    /** @param priceSource 점이 없으면 null */
    public record Returns(
            Interval interval, Range range, Market market, LocalDate from, LocalDate to, List<PointView> points,
            List<OwnedPointView> ownPoints, int excludedInstrumentCount, PriceSource priceSource) {
    }

    static final int MAX_YEARS = 5;
    static final int MAX_EVENTS_PER_POINT = 5;
    /** 조회 구간 첫 날의 "앞 종가"를 찾으려고 더 읽는 날 수. 긴 연휴보다 길다. */
    private static final int LOOK_BACK_DAYS = 31;
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");
    private static final Set<EntryType> EVENT_TYPES =
            Set.of(EntryType.BUY, EntryType.SELL, EntryType.CASH_IN, EntryType.CASH_OUT);

    private final PortfolioService portfolios;
    private final ReturnsStore store;
    private final DailyCloseStore closes;
    private final SnapshotStore snapshots;
    private final Clock clock;

    public PortfolioReturnsService(
            PortfolioService portfolios, ReturnsStore store, DailyCloseStore closes, SnapshotStore snapshots,
            Clock clock) {
        this.portfolios = portfolios;
        this.store = store;
        this.closes = closes;
        this.snapshots = snapshots;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Returns returns(UUID ownerUserId, UUID portfolioId, Interval interval, Range range, Market market) {
        portfolios.row(ownerUserId, portfolioId);
        LocalDate to = market.lastSettledDate(clock.instant());
        LocalDate from = range.startBefore(to);

        List<AllocationSpan> spans = store.allocations(portfolioId).stream().filter(market::includes).toList();
        Map<UUID, List<AllocationSpan>> bySlot = new LinkedHashMap<>();
        for (AllocationSpan span : spans) {
            bySlot.computeIfAbsent(span.assetSlotId(), key -> new ArrayList<>()).add(span);
        }
        List<TradeLine> lines = store.lines(bySlot.keySet());

        Map<UUID, NavigableMap<LocalDate, Running>> states = states(bySlot, lines);

        Set<UUID> instrumentIds = spans.stream()
                .filter(span -> !span.cash())
                .map(AllocationSpan::instrumentId)
                .collect(Collectors.toCollection(TreeSet::new));
        Closes known = closes.closes(instrumentIds, from.minusDays(LOOK_BACK_DAYS), to);
        // 수익금 통화로 바꾸는 값. 미장은 달러 그대로이므로 환율을 쓰지 않는다.
        Map<String, BigDecimal> fxRates =
                market == Market.US ? Map.of(market.profitCurrency(), BigDecimal.ONE) : fxRates(spans);

        List<Position<UUID>> positions = new ArrayList<>();
        List<OwnedSeries.Position<UUID>> owned = new ArrayList<>();
        for (Map.Entry<UUID, List<AllocationSpan>> slot : bySlot.entrySet()) {
            AllocationSpan first = slot.getValue().getFirst();
            if (first.cash()) {
                continue;
            }
            NavigableMap<LocalDate, Running> running = states.getOrDefault(slot.getKey(), new TreeMap<>());
            NavigableMap<LocalDate, Bar> bars = known.byInstrument().get(first.instrumentId());
            NavigableMap<LocalDate, Bar> usable = bars == null ? new TreeMap<>() : bars;
            BigDecimal fxRate = fxRates.get(first.currency());
            positions.add(new Position<>(
                    first.instrumentId(), fxRate, usable, day -> quantityAtEndOf(slot.getValue(), running, day)));
            owned.add(new OwnedSeries.Position<>(first.instrumentId(), fxRate, usable, day -> {
                Map.Entry<LocalDate, Running> state = running.floorEntry(day);
                return state == null ? Holding.NONE : new Holding(
                        quantityAtEndOf(slot.getValue(), running, day), state.getValue().averageCost(),
                        state.getValue().realized());
            }));
        }
        ReturnSeries.Result<UUID> result = ReturnSeries.calculate(positions, from, to, interval);
        OwnedSeries.Result<UUID> own = OwnedSeries.calculate(owned, from, to, interval);

        List<List<Event>> priceEvents = events(result.points().stream().map(Point::date).toList(), bySlot, lines, from);
        List<PointView> views = new ArrayList<>();
        for (int i = 0; i < result.points().size(); i++) {
            views.add(new PointView(result.points().get(i), shown(priceEvents.get(i)), hidden(priceEvents.get(i))));
        }
        List<List<Event>> ownEvents =
                events(own.points().stream().map(OwnedSeries.Point::date).toList(), bySlot, lines, from);
        List<OwnedPointView> ownViews = new ArrayList<>();
        for (int i = 0; i < own.points().size(); i++) {
            ownViews.add(new OwnedPointView(own.points().get(i), shown(ownEvents.get(i)), hidden(ownEvents.get(i))));
        }
        Set<UUID> excluded = new TreeSet<>(result.excluded());
        excluded.addAll(own.excluded());
        return new Returns(
                interval, range, market, from, to, views, ownViews, excluded.size(),
                views.isEmpty() && ownViews.isEmpty() ? null : source(known.sources()));
    }

    /** 지금까지의 확정 손익(원화). 개요의 총액 아래에 보여 준다. 환율을 모르는 통화의 몫은 넣지 않는다. */
    @Transactional(readOnly = true)
    public BigDecimal realizedProfitKrw(UUID ownerUserId, UUID portfolioId) {
        portfolios.row(ownerUserId, portfolioId);
        List<AllocationSpan> spans = store.allocations(portfolioId);
        Map<UUID, List<AllocationSpan>> bySlot = new LinkedHashMap<>();
        for (AllocationSpan span : spans) {
            bySlot.computeIfAbsent(span.assetSlotId(), key -> new ArrayList<>()).add(span);
        }
        Map<String, BigDecimal> fxRates = fxRates(spans);
        BigDecimal total = BigDecimal.ZERO;
        for (Map.Entry<UUID, NavigableMap<LocalDate, Running>> state : states(bySlot, store.lines(bySlot.keySet())).entrySet()) {
            BigDecimal fxRate = fxRates.get(bySlot.get(state.getKey()).getFirst().currency());
            if (fxRate != null && !state.getValue().isEmpty()) {
                total = total.add(state.getValue().lastEntry().getValue().realized().multiply(fxRate));
            }
        }
        return total.setScale(4, java.math.RoundingMode.HALF_UP);
    }

    /**
     * 자산별로 거래일 순서의 보유 수량·이동평균 단가·확정 손익을 만든다(ADR 0025의 단가 규칙: 살 때 섞고, 팔 때는 그대로,
     * 다 팔면 비운다). 판 수량의 확정 손익은 그 거래일에 이 포트폴리오가 담고 있던 비율만큼만 넣는다.
     */
    private static Map<UUID, NavigableMap<LocalDate, Running>> states(
            Map<UUID, List<AllocationSpan>> bySlot, List<TradeLine> lines) {
        Map<UUID, NavigableMap<LocalDate, Running>> states = new HashMap<>();
        for (TradeLine line : lines) {
            List<AllocationSpan> spans = bySlot.get(line.assetSlotId());
            if (spans.getFirst().cash() || line.quantity() == null) {
                continue;
            }
            NavigableMap<LocalDate, Running> history = states.computeIfAbsent(line.assetSlotId(), key -> new TreeMap<>());
            Running before = history.isEmpty()
                    ? new Running(BigDecimal.ZERO, null, BigDecimal.ZERO) : history.lastEntry().getValue();
            Running after = switch (line.type()) {
                case OPENING_POSITION, BUY -> new Running(
                        before.quantity().add(line.quantity()),
                        LedgerMath.mixCost(before.quantity(), before.averageCost(), line.quantity(), line.unitPrice()),
                        before.realized());
                case SELL -> {
                    BigDecimal left = before.quantity().subtract(line.quantity());
                    BigDecimal gained = BigDecimal.ZERO;
                    if (before.averageCost() != null && line.unitPrice() != null && before.quantity().signum() > 0) {
                        gained = line.unitPrice().subtract(before.averageCost()).multiply(line.quantity())
                                .multiply(shareOn(spans, before.quantity(), line.tradeDate()));
                    }
                    yield new Running(left, left.signum() > 0 ? before.averageCost() : null, before.realized().add(gained));
                }
                case ADJUSTMENT -> {
                    BigDecimal changed = before.quantity().add(line.quantity());
                    yield new Running(changed, changed.signum() > 0 ? before.averageCost() : null, before.realized());
                }
                default -> before;
            };
            history.put(line.tradeDate(), after);
        }
        return states;
    }

    /** 그 거래일에 이 포트폴리오가 그 자산을 담고 있던 비율(0~1). 전량 배정이면 1이다. */
    private static BigDecimal shareOn(List<AllocationSpan> spans, BigDecimal heldBefore, LocalDate day) {
        Instant start = endOf(day.minusDays(1));
        Instant end = endOf(day);
        for (AllocationSpan span : spans) {
            if (span.validFrom().isBefore(end) && (span.validTo() == null || span.validTo().isAfter(start))) {
                return span.quantity() == null ? BigDecimal.ONE
                        : span.quantity().min(heldBefore).divide(heldBefore, java.math.MathContext.DECIMAL64);
            }
        }
        return BigDecimal.ZERO;
    }

    /** 그날 끝(한국 시각)에 유효한 배정의 수량. 전량 배정이면 그날까지의 거래 합계다. */
    private static BigDecimal quantityAtEndOf(
            List<AllocationSpan> spans, NavigableMap<LocalDate, Running> running, LocalDate day) {
        Instant end = endOf(day);
        for (AllocationSpan span : spans) {
            if (span.validFrom().isBefore(end) && (span.validTo() == null || !span.validTo().isBefore(end))) {
                if (span.quantity() != null) {
                    return span.quantity();
                }
                Map.Entry<LocalDate, Running> entry = running.floorEntry(day);
                return entry == null ? BigDecimal.ZERO : entry.getValue().quantity();
            }
        }
        return BigDecimal.ZERO;
    }

    private Map<String, BigDecimal> fxRates(List<AllocationSpan> spans) {
        Set<String> foreign = spans.stream()
                .filter(span -> !span.cash() && !"KRW".equals(span.currency()))
                .map(AllocationSpan::currency)
                .collect(Collectors.toCollection(TreeSet::new));
        Map<String, BigDecimal> rates = new HashMap<>();
        rates.put("KRW", BigDecimal.ONE);
        for (Map.Entry<String, QuoteRef> entry : snapshots.currentFxRates(foreign).entrySet()) {
            rates.put(entry.getKey(), entry.getValue().quote().value());
        }
        return rates;
    }

    /** 거래는 거래일이 그 점의 날짜 이하인 첫 점에 붙는다(휴장일의 거래는 다음 거래일 점에). */
    private static List<List<Event>> events(
            List<LocalDate> dates, Map<UUID, List<AllocationSpan>> bySlot, List<TradeLine> lines, LocalDate from) {
        List<List<Event>> events = new ArrayList<>();
        dates.forEach(date -> events.add(new ArrayList<>()));
        int index = 0;
        for (TradeLine line : lines) {
            if (!EVENT_TYPES.contains(line.type()) || line.tradeDate().isBefore(from)) {
                continue;
            }
            List<AllocationSpan> spans = bySlot.get(line.assetSlotId());
            if (!allocatedOn(spans, line.tradeDate())) {
                continue;
            }
            while (index < dates.size() && dates.get(index).isBefore(line.tradeDate())) {
                index++;
            }
            if (index == dates.size()) {
                break;
            }
            AllocationSpan slot = spans.getFirst();
            events.get(index).add(slot.cash()
                    ? new Event(line.type(), line.tradeDate(), null, null, null, slot.currency(), line.cashAmount())
                    : new Event(
                            line.type(), line.tradeDate(), slot.symbol(), slot.name(), line.quantity(), null, null));
        }
        return events;
    }

    private static List<Event> shown(List<Event> all) {
        return List.copyOf(all.subList(0, Math.min(all.size(), MAX_EVENTS_PER_POINT)));
    }

    private static int hidden(List<Event> all) {
        return Math.max(0, all.size() - MAX_EVENTS_PER_POINT);
    }

    /** 그 거래일 하루 중 한 번이라도 이 포트폴리오에 담겨 있었는지. */
    private static boolean allocatedOn(List<AllocationSpan> spans, LocalDate day) {
        Instant start = endOf(day.minusDays(1));
        Instant end = endOf(day);
        return spans.stream().anyMatch(span ->
                span.validFrom().isBefore(end) && (span.validTo() == null || span.validTo().isAfter(start)));
    }

    private static Instant endOf(LocalDate day) {
        return day.plusDays(1).atStartOfDay(SERVICE_ZONE).toInstant();
    }

    private static PriceSource source(Set<String> sources) {
        return sources.size() > 1 ? PriceSource.MIXED : PriceSource.valueOf(sources.iterator().next());
    }
}
