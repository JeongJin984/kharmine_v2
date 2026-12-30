package com.kharmine.common.application.accountimport;

import com.kharmine.common.application.accountimport.BrokerAccountReader.Balance;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Broker;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Cash;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Credentials;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Unsupported;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.marketdata.MarketDataException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.transaction.annotation.Transactional;

/**
 * 계좌 불러오기 (SPEC 6.1, ADR 0020). 두 단계이고 서로 이어진 상태가 없다.
 *
 * <ol>
 *   <li>{@link #preview}: 키로 증권사 잔고를 한 번 읽어 돌려준다. 아무것도 저장하지 않는다(트랜잭션도 없다).</li>
 *   <li>{@link #save}: 사용자가 저장을 고르면 보유 목록만 받아 계좌·원장·포트폴리오를 한 번에 만든다. 키는 받지 않는다.</li>
 * </ol>
 * core만 이 객체를 만든다. admin·worker에는 사용자의 키를 받을 방법이 없다.
 */
public class AccountImportService {

    /** 불러온 종목 한 줄. {@code instrumentId}가 없으면 저장할 수 없고 {@code unsupported}가 이유다. */
    public record PreviewHolding(
            UUID instrumentId, String market, String symbol, String name, String currency, BigDecimal quantity,
            BigDecimal averageCost, Unsupported unsupported) {
    }

    public record Preview(Broker broker, List<PreviewHolding> holdings, List<Cash> cash, boolean overseasRead) {
    }

    public record SaveHolding(UUID instrumentId, BigDecimal quantity, BigDecimal averageCost) {
    }

    static final int MAX_PER_MINUTE = 5;
    private static final int MAX_CONCURRENT = 4;
    private static final int AMOUNT_SCALE = 10;
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");
    private static final String NOTE = "계좌 불러오기";

    private final Map<Broker, BrokerAccountReader> readers;
    private final LedgerStore store;
    private final AssetAccountService accounts;
    private final LedgerService ledger;
    private final PortfolioService portfolios;
    private final Clock clock;
    private final Semaphore running = new Semaphore(MAX_CONCURRENT);
    private final Map<UUID, Deque<Instant>> attempts = new HashMap<>();

    /** @param readers 이 프로세스에서 켜진 증권사. 비어 있으면 불러오기가 꺼진 것이다 */
    public AccountImportService(
            Map<Broker, BrokerAccountReader> readers, LedgerStore store, AssetAccountService accounts, LedgerService ledger,
            PortfolioService portfolios, Clock clock) {
        this.readers = Map.copyOf(readers);
        this.store = store;
        this.accounts = accounts;
        this.ledger = ledger;
        this.portfolios = portfolios;
        this.clock = clock;
    }

    public Preview preview(UUID ownerUserId, Broker broker, Credentials credentials) {
        requireEnabled(broker);
        requireKey(credentials.appKey(), "appKey", "앱키를 확인해 주세요.");
        requireKey(credentials.appSecret(), "appSecret", "시크릿키를 확인해 주세요.");
        countAttempt(ownerUserId);
        if (!running.tryAcquire()) {
            throw rateLimited(5);
        }
        Balance balance;
        try {
            balance = readers.get(broker).read(credentials);
        } catch (MarketDataException e) {
            throw switch (e.kind()) {
                case AUTH_FAILED -> new DomainException(
                        ErrorCode.BROKER_CREDENTIALS_REJECTED,
                        broker.displayName() + "이 키를 받아들이지 않았습니다. 앱키와 시크릿키를 확인해 주세요.");
                case RATE_LIMITED -> rateLimited(Math.max(1, e.retryAfterSeconds()));
                case TIMEOUT, SERVER_ERROR -> new DomainException(
                        ErrorCode.BROKER_UNAVAILABLE,
                        broker.displayName() + "에서 잔고를 받지 못했습니다. 잠시 후 다시 시도해 주세요.");
            };
        } finally {
            running.release();
        }
        return new Preview(
                broker, balance.holdings().stream().map(this::match).toList(), balance.cash(), balance.overseasRead());
    }

    /**
     * 계좌 하나, 보유 등록(OPENING_POSITION)과 입금, 그 계좌 전체가 배정된 포트폴리오 하나를 만든다.
     * 하나라도 실패하면 아무것도 남지 않는다.
     *
     * @return 포트폴리오 ID
     */
    @Transactional
    public UUID save(UUID ownerUserId, Broker broker, String name, List<SaveHolding> holdings, List<Cash> cash) {
        requireEnabled(broker);
        int count = holdings.size() + cash.size();
        if (count == 0 || count > PortfolioService.MAX_SLOTS_PER_REQUEST) {
            throw invalid("holdings", "저장할 자산은 1~" + PortfolioService.MAX_SLOTS_PER_REQUEST + "개여야 합니다.");
        }
        Set<Object> seen = new HashSet<>();
        holdings.forEach(holding -> requireOnce(seen, holding.instrumentId()));
        cash.forEach(item -> requireOnce(seen, item.currency()));

        LocalDate today = LocalDate.now(clock.withZone(SERVICE_ZONE));
        UUID accountId = accounts.create(
                ownerUserId, name, broker.displayName(), null, null, AssetAccountKind.REAL).id();
        for (SaveHolding holding : holdings) {
            InstrumentRow instrument = holding.instrumentId() == null ? null
                    : store.findInstrument(holding.instrumentId()).orElse(null);
            if (instrument == null) {
                throw invalid("instrumentId", "종목을 찾을 수 없습니다.");
            }
            ledger.record(ownerUserId, new TransactionInput(accountId, new LedgerLine(
                    EntryType.OPENING_POSITION, today, instrument.id(), instrument.currency(), holding.quantity(),
                    holding.averageCost(), null, null, null, false, null, NOTE), null));
        }
        for (Cash item : cash) {
            ledger.record(ownerUserId, new TransactionInput(accountId, new LedgerLine(
                    EntryType.CASH_IN, today, null, item.currency(), null, null, null, null, item.amount(), false,
                    null, NOTE), null));
        }
        UUID portfolioId = portfolios.create(ownerUserId, name, null).id();
        portfolios.allocate(ownerUserId, portfolioId, store.slotsOfAccount(accountId).stream()
                .map(slot -> new PortfolioService.SlotShare(slot.assetSlotId(), null))
                .toList());
        return portfolioId;
    }

    /**
     * 증권사 종목을 우리 종목 목록과 코드로만 맞춘다. 이름으로 짐작하지 않는다.
     * 증권사가 시장을 알려 주지 않은 종목은 코드와 통화가 같은 종목이 하나뿐일 때만 맞춘다.
     */
    private PreviewHolding match(BrokerAccountReader.Holding holding) {
        Unsupported reason = holding.unsupported();
        InstrumentRow instrument = null;
        if (reason == null) {
            List<InstrumentRow> found = holding.symbol().isEmpty() ? List.of()
                    : store.searchInstruments(holding.market(), holding.symbol(), 5).stream()
                            .filter(row -> row.symbol().equals(holding.symbol())
                                    && row.currency().equals(holding.currency()))
                            .toList();
            instrument = found.isEmpty() || holding.market().isBlank() && found.size() > 1 ? null : found.getFirst();
            if (instrument == null) {
                reason = Unsupported.UNKNOWN_INSTRUMENT;
            } else if (!instrument.fractionalAllowed() && holding.quantity().stripTrailingZeros().scale() > 0) {
                reason = Unsupported.FRACTIONAL_QUANTITY;
            }
        }
        BigDecimal cost = holding.averageCost() == null ? null
                : holding.averageCost().setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        return reason != null
                ? new PreviewHolding(null, null, holding.symbol(), holding.name(), holding.currency(),
                        holding.quantity(), cost, reason)
                : new PreviewHolding(instrument.id(), instrument.venueMic(), instrument.symbol(), instrument.name(),
                        instrument.currency(), holding.quantity(), cost, null);
    }

    /** 이 프로세스에서 계좌 불러오기가 켜져 있는지. 꺼져 있으면 화면은 버튼을 그리지 않는다(증권사 키를 받지 않기 위해서다). */
    public boolean enabled() {
        return !readers.isEmpty();
    }

    private void requireEnabled(Broker broker) {
        if (broker == null) {
            throw invalid("broker", "증권사를 선택해 주세요.");
        }
        if (!readers.containsKey(broker)) {
            throw new DomainException(ErrorCode.PROVIDER_NOT_IMPLEMENTED, "계좌 불러오기를 쓸 수 없는 환경입니다.");
        }
    }

    private static void requireKey(String value, String field, String message) {
        // 값은 오류에 넣지 않는다.
        if (value == null || !value.matches("[\\x21-\\x7E]{8,200}")) {
            throw invalid(field, message);
        }
    }

    private static void requireOnce(Set<Object> seen, Object key) {
        if (key == null || !seen.add(key)) {
            throw invalid("holdings", "같은 자산을 두 번 넣을 수 없습니다.");
        }
    }

    private void countAttempt(UUID userId) {
        Instant now = clock.instant();
        synchronized (attempts) {
            attempts.values().forEach(times -> times.removeIf(at -> !at.plus(WINDOW).isAfter(now)));
            attempts.values().removeIf(Deque::isEmpty);
            Deque<Instant> recent = attempts.computeIfAbsent(userId, id -> new ArrayDeque<>());
            if (recent.size() >= MAX_PER_MINUTE) {
                throw rateLimited(Duration.between(now, recent.peekFirst().plus(WINDOW)).toSeconds() + 1);
            }
            recent.addLast(now);
        }
    }

    private static DomainException rateLimited(long seconds) {
        return new DomainException(ErrorCode.RATE_LIMITED, "시도가 너무 많습니다. 잠시 후 다시 시도해 주세요.",
                Map.of("retryAfterSeconds", Long.toString(seconds)));
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
