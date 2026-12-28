package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.RequestView;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.marketdata.MarketDataStore.MarketStatus;
import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.application.portfolio.SnapshotStore;
import com.kharmine.common.application.portfolio.SnapshotStore.AllocatedHolding;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.Freshness;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 시세 갱신 요청 접수와 상태 조회 (SPEC 13장, ARCH 8장). api 프로세스가 쓴다.
 *
 * <p>여기서는 제공자를 부르지 않는다. 범위에서 종목을 정해 작업 큐에 저장하고 끝낸다(202). 실제 호출은 worker가 한다.
 */
@Service
public class MarketDataRequestService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    public enum Scope {
        DASHBOARD,
        ASSETS,
        ACCOUNT,
        PORTFOLIO,
        /** 거래 입력에서 고른 종목 하나. 보유하지 않아도 된다 (ADR 0021). */
        INSTRUMENT
    }

    /** 같은 범위·같은 자산의 화면 열기 요청은 이 시간 안이면 하나로 합친다. */
    private static final Duration PAGE_OPEN_MERGE_WINDOW = Duration.ofSeconds(10);

    /** 종목 하나 갱신은 아무 종목이나 고를 수 있으므로 사용자당 횟수를 제한한다. api는 한 프로세스다. */
    private static final int INSTRUMENT_REQUESTS_PER_MINUTE = 20;

    /** 저장된 마지막 가격. 받은 적이 없으면 {@code quote}가 null이다. */
    public record InstrumentQuote(InstrumentRow instrument, Quote quote, Freshness freshness) {
    }

    public record Accepted(RequestView request, boolean merged) {
    }

    private final JobQueue queue;
    private final MarketDataStore store;
    private final LedgerStore ledger;
    private final PortfolioStore portfolios;
    private final SnapshotStore snapshots;
    private final Ids ids;
    private final Clock clock;
    private final Map<UUID, Deque<Instant>> instrumentRequests = new HashMap<>();

    public MarketDataRequestService(
            JobQueue queue, MarketDataStore store, LedgerStore ledger, PortfolioStore portfolios,
            SnapshotStore snapshots, Ids ids, Clock clock) {
        this.queue = queue;
        this.portfolios = portfolios;
        this.snapshots = snapshots;
        this.store = store;
        this.ledger = ledger;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public Accepted requestRefresh(UUID userId, Scope scope, UUID targetId, TriggerSource trigger) {
        if (scope == null) {
            throw invalid("scope", "갱신할 범위를 지정해 주세요.");
        }
        if (trigger != TriggerSource.PAGE_OPEN && trigger != TriggerSource.BUTTON) {
            throw invalid("trigger", "trigger는 PAGE_OPEN 또는 BUTTON이어야 합니다.");
        }
        UUID accountId = null;
        UUID portfolioId = null;
        switch (scope) {
            case DASHBOARD, ASSETS -> {
                if (targetId != null) {
                    throw invalid("targetId", "이 범위에는 대상을 지정하지 않습니다.");
                }
            }
            case ACCOUNT -> {
                if (targetId == null) {
                    throw invalid("targetId", "계좌를 지정해 주세요.");
                }
                // 소유자 조건으로 찾는다. 남의 계좌는 404.
                ledger.findAccount(targetId, userId)
                        .orElseThrow(() -> new DomainException(
                                ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
                accountId = targetId;
            }
            case PORTFOLIO -> {
                if (targetId == null) {
                    throw invalid("targetId", "포트폴리오를 지정해 주세요.");
                }
                // 소유자 조건으로 찾는다. 남의 포트폴리오는 404.
                portfolios.findPortfolio(targetId, userId)
                        .orElseThrow(() -> new DomainException(
                                ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
                portfolioId = targetId;
            }
            case INSTRUMENT -> {
                if (targetId == null) {
                    throw invalid("targetId", "종목을 지정해 주세요.");
                }
                requireInstrument(targetId);
                countInstrumentRequest(userId);
            }
        }
        Instant now = clock.instant();
        String scopeKey = scope.name() + (targetId == null ? "" : ":" + targetId);

        if (trigger == TriggerSource.BUTTON) {
            // 갱신 버튼은 사용자당 정해진 간격(기본 30초)에 한 번.
            Duration cooldown = Duration.ofSeconds(store.settings().refreshButtonCooldownSeconds());
            Optional<RequestView> recent =
                    queue.latestRequest(userId, JobType.PRICE_REFRESH, TriggerSource.BUTTON, null, now.minus(cooldown));
            if (recent.isPresent()) {
                long retryAfter = Math.max(1, Duration.between(now, recent.get().createdAt().plus(cooldown)).toSeconds());
                throw new DomainException(
                        ErrorCode.RATE_LIMITED,
                        "시세 갱신은 잠시 후 다시 할 수 있습니다.",
                        Map.of("retryAfterSeconds", Long.toString(retryAfter)));
            }
        }

        // 종목·통화만 담는다. 사용자·계좌·수량은 작업 파라미터에 넣지 않는다(제공자에게 갈 정보가 아니다).
        Set<UUID> instruments = new TreeSet<>();
        Set<String> currencies = new TreeSet<>();
        if (scope == Scope.INSTRUMENT) {
            instruments.add(targetId);
            // 외화 종목이면 환율도 받는다. 모자란 현금을 원화로 보여 줄 때 쓴다.
            String currency = requireInstrument(targetId).currency();
            if (!AssetValuation.BASE_CURRENCY.equals(currency)) {
                currencies.add(currency);
            }
        } else if (portfolioId != null) {
            // 그 포트폴리오에 배정된 자산과, 현재 계획의 목표 종목(보유하지 않아도 가격을 보여 준다).
            for (AllocatedHolding holding : snapshots.currentHoldings(portfolioId)) {
                if (holding.instrumentId() != null) {
                    instruments.add(holding.instrumentId());
                }
                if (!AssetValuation.BASE_CURRENCY.equals(holding.currency())) {
                    currencies.add(holding.currency());
                }
            }
            instruments.addAll(portfolios.targetInstrumentIds(userId, portfolioId));
        } else {
            instruments.addAll(store.heldInstrumentIds(userId, accountId));
            currencies.addAll(store.heldForeignCurrencies(userId, accountId));
            if (accountId == null) {
                instruments.addAll(portfolios.targetInstrumentIds(userId, null));
            }
        }
        String parameters = PriceTaskParameters.toJson(scopeKey, instruments, currencies);
        if (trigger == TriggerSource.PAGE_OPEN) {
            // 앞선 요청이 지금 필요한 종목·통화를 모두 담고 있을 때만 합친다. 그 사이 자산이 늘었으면 새로 요청한다.
            Optional<RequestView> recent = queue.latestRequest(
                    userId, JobType.PRICE_REFRESH, TriggerSource.PAGE_OPEN, parameters,
                    now.minus(PAGE_OPEN_MERGE_WINDOW));
            if (recent.isPresent()) {
                return new Accepted(recent.get(), true);
            }
        }
        UUID requestId = ids.next();
        queue.enqueue(
                new NewRequest(
                        requestId, JobType.PRICE_REFRESH, trigger, ExecutionMode.LIGHTWEIGHT, userId, userId,
                        JobQueue.PRIORITY_INTERACTIVE, parameters, null, false),
                List.of(new NewTask(ids.next(), "INSTRUMENT_BATCH", scopeKey, parameters)),
                now);
        return new Accepted(queue.findRequest(requestId, userId).orElseThrow(), false);
    }

    /** 저장된 마지막 가격만 읽는다. 제공자를 부르지 않는다. */
    @Transactional(readOnly = true)
    public InstrumentQuote quote(UUID instrumentId) {
        InstrumentRow instrument = requireInstrument(instrumentId);
        Quote quote = store.priceQuotes(List.of(instrumentId)).get(instrumentId);
        return new InstrumentQuote(instrument, quote, AssetValuation.freshness(quote, clock.instant()));
    }

    private InstrumentRow requireInstrument(UUID instrumentId) {
        return ledger.findInstrument(instrumentId)
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
    }

    private void countInstrumentRequest(UUID userId) {
        Instant now = clock.instant();
        Duration window = Duration.ofMinutes(1);
        synchronized (instrumentRequests) {
            instrumentRequests.values().forEach(times -> times.removeIf(at -> !at.plus(window).isAfter(now)));
            instrumentRequests.values().removeIf(Deque::isEmpty);
            Deque<Instant> recent = instrumentRequests.computeIfAbsent(userId, id -> new ArrayDeque<>());
            if (recent.size() >= INSTRUMENT_REQUESTS_PER_MINUTE) {
                long seconds = Duration.between(now, recent.peekFirst().plus(window)).toSeconds() + 1;
                throw new DomainException(
                        ErrorCode.RATE_LIMITED, "현재가 조회가 너무 많습니다. 잠시 후 다시 시도해 주세요.",
                        Map.of("retryAfterSeconds", Long.toString(seconds)));
            }
            recent.addLast(now);
        }
    }

    /** 본인의 갱신 요청만 볼 수 있다. 남의 것·전역 스케줄 작업은 404. */
    @Transactional(readOnly = true)
    public RequestView refreshStatus(UUID userId, UUID refreshId) {
        return queue.findRequest(refreshId, userId)
                .filter(request -> request.type() == JobType.PRICE_REFRESH)
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
    }

    @Transactional(readOnly = true)
    public RequestView ownJob(UUID userId, UUID jobRequestId) {
        return queue.findRequest(jobRequestId, userId)
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
    }

    @Transactional(readOnly = true)
    public MarketStatus status() {
        return store.status(clock.instant());
    }

    /** 이 사용자의 외화 자산에 쓰는 환율이 오늘 고시된 것이 아니면 그 고시일(KST). 문구로 알려 주기 위한 값이다. */
    @Transactional(readOnly = true)
    public Optional<LocalDate> pastFxRateDate(UUID userId) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), KST);
        return store.oldestLiveFxAsOf(store.heldForeignCurrencies(userId, null))
                .map(asOf -> LocalDate.ofInstant(asOf, KST))
                .filter(date -> date.isBefore(today));
    }

    @Transactional(readOnly = true)
    public int refreshButtonCooldownSeconds() {
        return store.settings().refreshButtonCooldownSeconds();
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
