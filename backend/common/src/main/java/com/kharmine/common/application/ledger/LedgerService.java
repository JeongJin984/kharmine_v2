package com.kharmine.common.application.ledger;

import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.ledger.LedgerStore.EntryFilter;
import com.kharmine.common.application.ledger.LedgerStore.EntryPosition;
import com.kharmine.common.application.ledger.LedgerStore.EntryRow;
import com.kharmine.common.application.ledger.LedgerStore.HoldingRow;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.portfolio.AllocationShares;
import com.kharmine.common.application.portfolio.AllocationShares.Acquisition;
import com.kharmine.common.application.portfolio.AllocationShares.Destination;
import com.kharmine.common.application.portfolio.AllocationShares.Impact;
import com.kharmine.common.application.portfolio.AllocationShares.Reduction;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.portfolio.SnapshotStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.ledger.LedgerMath;
import com.kharmine.common.domain.ledger.LedgerMath.CashHolding;
import com.kharmine.common.domain.ledger.LedgerMath.SecurityHolding;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import com.kharmine.common.domain.valuation.AssetValuation;
import com.kharmine.common.domain.valuation.AssetValuation.Quote;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 거래 원장 (SPEC 6장, ARCH 12.2). 보유는 원장 합계이고(INV-09), 정정·삭제는 새 리비전으로 남기며
 * 최신 리비전만 합산한다(INV-05·08).
 *
 * <p>변경 한 건의 순서: 계좌 행 잠금 → 새 리비전 저장 → 영향받은 슬롯의 보유를 원장에서 다시 계산 →
 * 결과 수량·현금이 음수면 전체 롤백(422) → 계좌 {@code ledger_generation} 증가. 모두 한 트랜잭션이다.
 */
@Service
public class LedgerService {

    /** 서비스 날짜 기준(미래 날짜 판정). */
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    private static final String SHORTFALL_NOTE = "매수에 모자란 금액을 입금으로 기록";

    /**
     * 거래 입력. ADJUSTMENT는 {@code line.adjustmentTarget()}만 채워 보낸다(차이는 서버가 계산).
     * {@code affectsCash}가 null이면 계좌의 기본값을 쓴다(매수·매도의 현금 반영 여부).
     */
    public record TransactionInput(UUID accountId, LedgerLine line, Boolean affectsCash) {
    }

    public record TransactionResult(EntryRow entry, List<HoldingRow> changedHoldings) {
    }

    /**
     * 저장하지 않고 계산한 결과 보유. 해당 없으면 null.
     *
     * @param tradeAmount 수량 × 단가(수수료·세금 제외)
     * @param cashShortfall 현금이 모자라 저장할 수 없으면 모자란 금액
     * @param cashNeededKrw 모자란 금액(입금이면 입금액)을 지금 환율로 바꾼 원화. 원화이거나 환율이 없으면 null
     * @param fx 그때 쓴 환율. 원화이거나 아직 받지 못했으면 null
     * @param allocationImpacts 이 거래로 줄어드는 자산 중 여러 포트폴리오에 나눠 배정된 것
     */
    public record Preview(
            BigDecimal resultingQuantity, BigDecimal resultingCash, String cashCurrency, BigDecimal tradeAmount,
            BigDecimal cashShortfall, BigDecimal cashNeededKrw, Quote fx, List<Impact> allocationImpacts) {
    }

    private record Slot(SlotKind kind, UUID instrumentId, String currency) {
    }

    private final LedgerStore store;
    private final RecalculationRequests recalculations;
    private final BadgeService badges;
    private final AllocationShares shares;
    private final SnapshotStore snapshots;
    private final Ids ids;
    private final Clock clock;

    public LedgerService(
            LedgerStore store, RecalculationRequests recalculations, BadgeService badges, AllocationShares shares,
            SnapshotStore snapshots, Ids ids, Clock clock) {
        this.store = store;
        this.recalculations = recalculations;
        this.badges = badges;
        this.shares = shares;
        this.snapshots = snapshots;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public TransactionResult record(UUID ownerUserId, TransactionInput input) {
        return record(ownerUserId, input, false, List.of(), null);
    }

    /**
     * @param depositShortfall 매수에 현금이 모자라면 모자란 만큼 같은 날짜의 입금을 먼저 기록한다. 둘은 한 트랜잭션이다.
     * @param reductions 나눠 배정한 자산이 줄 때 어느 배정에서 얼마를 줄일지
     * @param destination 산 수량(입금이면 금액)을 바로 담을 포트폴리오. 매수·입금에만 쓰고, null이면 미배정으로 둔다
     */
    @Transactional
    public TransactionResult record(UUID ownerUserId, TransactionInput input, boolean depositShortfall,
            List<Reduction> reductions, Destination destination) {
        UUID restAccountId = destination == null || destination.restAccountId() == null
                || destination.restAccountId().equals(input.accountId()) ? null : destination.restAccountId();
        AccountRow account;
        AccountRow restAccount = null;
        if (restAccountId == null) {
            account = lockWritableAccount(ownerUserId, input.accountId());
        } else if (input.accountId() != null && restAccountId.compareTo(input.accountId()) < 0) {
            // 계좌 둘은 언제나 ID 순서로 잠근다.
            restAccount = lockWritableAccount(ownerUserId, restAccountId);
            account = lockWritableAccount(ownerUserId, input.accountId());
        } else {
            account = lockWritableAccount(ownerUserId, input.accountId());
            restAccount = lockWritableAccount(ownerUserId, restAccountId);
        }
        LedgerLine line = prepare(account, input, null);
        BigDecimal rest = restAccount == null ? BigDecimal.ZERO : restOf(line, destination);
        boolean acquires = acquires(line);
        UUID boughtSlot = null;
        UUID restSlot = null;
        Acquisition acquisition = null;
        if (acquires || destination != null) {
            if (destination != null && line.type() != EntryType.BUY && line.type() != EntryType.CASH_IN) {
                throw new DomainException(
                        ErrorCode.INVALID_REQUEST, "포트폴리오에 바로 담기는 매수와 입금에서만 할 수 있습니다.",
                        Map.of("field", "portfolioId"));
            }
            Map<Slot, UUID> slots = ensureSlots(ownerUserId, account, slotsOf(line));
            if (destination != null) {
                List<UUID> touched = new ArrayList<>(slots.values());
                if (rest.signum() > 0) {
                    Slot security = new Slot(SlotKind.SECURITY, line.instrumentId(), null);
                    restSlot = ensureSlots(ownerUserId, restAccount, Set.of(security)).get(security);
                    touched.add(restSlot);
                }
                shares.lockForPurchase(ownerUserId, touched, destination.portfolioId());
            } else {
                shares.lockPortfolios(ownerUserId, slots.values());
            }
            boughtSlot = slots.get(acquires
                    ? new Slot(SlotKind.SECURITY, line.instrumentId(), null)
                    : new Slot(SlotKind.CASH, null, line.currency()));
            acquisition = new Acquisition(
                    store.cachedQuantity(boughtSlot).orElse(BigDecimal.ZERO), shares.averageCostOf(boughtSlot),
                    acquires ? line.quantity() : line.cashAmount(), acquires ? line.unitPrice() : null);
        }
        if (depositShortfall && line.type() == EntryType.BUY && touchesCash(line)) {
            BigDecimal before =
                    LedgerMath.foldCash(store.currentCashLines(account.id(), line.currency())).amount();
            BigDecimal shortfall = LedgerMath.cashShortfall(before, before.add(LedgerMath.cashDelta(line)));
            if (shortfall != null) {
                // 입금과 매수가 포트폴리오를 두 번에 나눠 잠그지 않게 먼저 한꺼번에 잠근다.
                shares.lockPortfolios(ownerUserId, ensureSlots(ownerUserId, account, slotsOf(line)).values());
                insert(ownerUserId, account, new LedgerLine(
                        EntryType.CASH_IN, line.tradeDate(), null, line.currency(), null, null, null, null,
                        shortfall.setScale(DecimalPolicy.AMOUNT_SCALE, RoundingMode.CEILING), false, null,
                        SHORTFALL_NOTE), List.of());
            }
        }
        TransactionResult result = insert(ownerUserId, account, line, reductions);
        if (destination != null) {
            // 다른 계좌에서 샀으면 산 만큼은 이 계좌의 몫에 더하고, 나머지는 원래 계좌의 보유분으로 맞춘다.
            shares.addPurchase(ownerUserId, boughtSlot, acquisition, restAccount == null ? destination
                    : new Destination(destination.portfolioId(), null, null, destination.fixWholeAllocation()));
            if (restSlot != null) {
                shares.addPurchase(ownerUserId, restSlot, new Acquisition(
                        store.cachedQuantity(restSlot).orElse(BigDecimal.ZERO), shares.averageCostOf(restSlot),
                        BigDecimal.ZERO, null),
                        new Destination(destination.portfolioId(), rest, null, false));
            }
        } else if (acquires) {
            shares.addCostToWhole(boughtSlot, acquisition);
        }
        return result;
    }

    /** 산 수량을 빼고 원래 계좌의 보유분에서 담을 수량. */
    private static BigDecimal restOf(LedgerLine line, Destination destination) {
        if (line.type() != EntryType.BUY || destination.quantity() == null
                || destination.quantity().compareTo(line.quantity()) < 0) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "다른 계좌의 보유분을 함께 담으려면 매수이고, 담을 수량이 산 수량 이상이어야 합니다.",
                    Map.of("field", "portfolioRestAccountId"));
        }
        return destination.quantity().subtract(line.quantity());
    }

    private TransactionResult insert(
            UUID ownerUserId, AccountRow account, LedgerLine line, List<Reduction> reductions) {
        UUID entryId = ids.next();
        UUID revisionId = ids.next();
        store.insertEntry(entryId, ownerUserId, account.id(), clock.instant());
        store.insertRevision(revisionId, entryId, 1, line, ownerUserId, clock.instant());
        store.pointEntry(entryId, revisionId, false, 0, clock.instant());

        return finish(ownerUserId, account, entryId, slotsOf(line), reductions);
    }

    @Transactional
    public TransactionResult correct(UUID ownerUserId, UUID entryId, int expectedVersion, TransactionInput input) {
        // 거래 행을 먼저 잠근다. 같은 거래를 동시에 고치면 하나만 통과하고 나머지는 최신 버전을 보고 거부된다.
        EntryRow current = store.lockEntry(entryId, ownerUserId)
                .filter(entry -> !entry.deleted())
                .orElseThrow(AssetAccountService::notFound);
        AccountRow account = lockWritableAccount(ownerUserId, current.accountId());
        if (current.version() != expectedVersion) {
            throw versionConflict();
        }
        LedgerLine line = prepare(account, input, current.line());

        UUID revisionId = ids.next();
        store.insertRevision(revisionId, entryId, current.revisionNo() + 1, line, ownerUserId, clock.instant());
        if (!store.pointEntry(entryId, revisionId, false, expectedVersion, clock.instant())) {
            throw versionConflict();
        }
        Set<Slot> affected = new LinkedHashSet<>(slotsOf(current.line()));
        affected.addAll(slotsOf(line));
        TransactionResult result = finish(ownerUserId, account, entryId, affected, List.of());
        if (!sameAcquisition(current.line(), line)) {
            resetCosts(ownerUserId, account, current.line(), line);
        }
        return result;
    }

    private static boolean acquires(LedgerLine line) {
        return line.type() == EntryType.BUY || line.type() == EntryType.OPENING_POSITION;
    }

    /** 산 종목·수량·단가가 그대로인가(날짜·메모·수수료만 고쳤거나 둘 다 매수가 아니면 참). */
    private static boolean sameAcquisition(LedgerLine before, LedgerLine after) {
        if (!acquires(before) || !acquires(after)) {
            return !acquires(before) && !acquires(after);
        }
        return before.instrumentId().equals(after.instrumentId())
                && before.quantity().compareTo(after.quantity()) == 0
                && (before.unitPrice() == null || after.unitPrice() == null
                        ? before.unitPrice() == after.unitPrice()
                        : before.unitPrice().compareTo(after.unitPrice()) == 0);
    }

    /** 매수·최초 보유가 바뀐 종목의 배정 단가를 자산의 평균 단가로 다시 맞춘다. */
    private void resetCosts(UUID ownerUserId, AccountRow account, LedgerLine... changed) {
        Set<Slot> slots = new LinkedHashSet<>();
        for (LedgerLine line : changed) {
            if (acquires(line)) {
                slots.add(new Slot(SlotKind.SECURITY, line.instrumentId(), null));
            }
        }
        ensureSlots(ownerUserId, account, slots).values().forEach(shares::resetCost);
    }

    /** 삭제도 리비전으로 남긴다. 합계에서는 빠지고 이력에는 남는다. */
    @Transactional
    public TransactionResult delete(UUID ownerUserId, UUID entryId, int expectedVersion) {
        // 거래 행을 먼저 잠근다. 같은 거래를 동시에 고치면 하나만 통과하고 나머지는 최신 버전을 보고 거부된다.
        EntryRow current = store.lockEntry(entryId, ownerUserId)
                .filter(entry -> !entry.deleted())
                .orElseThrow(AssetAccountService::notFound);
        AccountRow account = lockWritableAccount(ownerUserId, current.accountId());
        if (current.version() != expectedVersion) {
            throw versionConflict();
        }
        UUID revisionId = ids.next();
        store.insertRevision(
                revisionId, entryId, current.revisionNo() + 1, current.line(), ownerUserId, clock.instant());
        if (!store.pointEntry(entryId, revisionId, true, expectedVersion, clock.instant())) {
            throw versionConflict();
        }
        TransactionResult result = finish(ownerUserId, account, entryId, slotsOf(current.line()), List.of());
        resetCosts(ownerUserId, account, current.line());
        return result;
    }

    /** 저장 전 결과 미리보기. 아무것도 바꾸지 않는다. */
    @Transactional(readOnly = true)
    public Preview preview(UUID ownerUserId, TransactionInput input, List<Reduction> reductions) {
        AccountRow account =
                store.findAccount(input.accountId(), ownerUserId).orElseThrow(AssetAccountService::notFound);
        requireActive(account);
        LedgerLine line = prepare(account, input, null);
        BigDecimal quantity = null;
        BigDecimal cash = null;
        BigDecimal shortfall = null;
        List<Impact> impacts = new ArrayList<>();
        if (touchesSecurity(line)) {
            BigDecimal before = LedgerMath.foldSecurity(
                            store.currentSecurityLines(account.id(), line.instrumentId()))
                    .quantity();
            quantity = DecimalPolicy.toAmountScale(before.add(LedgerMath.securityDelta(line)));
            LedgerMath.requireNonNegativeQuantity(quantity);
            addImpact(impacts, ownerUserId, account, SlotKind.SECURITY, line, before, quantity, reductions);
        }
        if (touchesCash(line)) {
            BigDecimal before =
                    LedgerMath.foldCash(store.currentCashLines(account.id(), line.currency())).amount();
            cash = DecimalPolicy.toAmountScale(before.add(LedgerMath.cashDelta(line)));
            shortfall = LedgerMath.cashShortfall(before, cash);
            addImpact(impacts, ownerUserId, account, SlotKind.CASH, line, before, cash, reductions);
        }
        // 외화 현금이 필요하면 환율과 원화 금액을 함께 알려 준다. 저장된 환율만 읽는다.
        Quote fx = cash == null || AssetValuation.BASE_CURRENCY.equals(line.currency())
                ? null
                : Optional.ofNullable(snapshots.currentFxRates(Set.of(line.currency())).get(line.currency()))
                        .map(SnapshotStore.QuoteRef::quote)
                        .orElse(null);
        BigDecimal needed = line.type() == EntryType.CASH_IN ? line.cashAmount() : shortfall;
        BigDecimal neededKrw = fx == null || needed == null
                ? null
                : DecimalPolicy.toAmountScale(needed.multiply(fx.value()));
        return new Preview(
                quantity, cash, cash == null ? null : line.currency(), LedgerMath.tradeAmount(line), shortfall,
                neededKrw, fx, impacts);
    }

    private void addImpact(
            List<Impact> impacts, UUID ownerUserId, AccountRow account, SlotKind kind, LedgerLine line,
            BigDecimal before, BigDecimal after, List<Reduction> reductions) {
        store.slotsOfAccount(account.id()).stream()
                .filter(slot -> slot.kind() == kind && (kind == SlotKind.SECURITY
                        ? line.instrumentId().equals(slot.instrumentId())
                        : line.currency().equals(slot.currency())))
                .findFirst()
                .map(slot -> shares.preview(ownerUserId, slot.assetSlotId(), kind, before, after, reductions))
                .ifPresent(impacts::add);
    }

    @Transactional(readOnly = true)
    public List<EntryRow> list(UUID ownerUserId, EntryFilter filter, EntryPosition after, int limit) {
        return store.listEntries(ownerUserId, filter, after, limit);
    }

    @Transactional(readOnly = true)
    public EntryRow get(UUID ownerUserId, UUID entryId) {
        return store.findEntry(entryId, ownerUserId).orElseThrow(AssetAccountService::notFound);
    }

    @Transactional(readOnly = true)
    public List<EntryRow> revisions(UUID ownerUserId, UUID entryId) {
        List<EntryRow> revisions = store.revisions(entryId, ownerUserId);
        if (revisions.isEmpty()) {
            throw AssetAccountService.notFound();
        }
        return revisions;
    }

    @Transactional(readOnly = true)
    public List<HoldingRow> holdings(UUID ownerUserId, UUID accountId) {
        if (accountId != null) {
            store.findAccount(accountId, ownerUserId).orElseThrow(AssetAccountService::notFound);
        }
        return store.holdings(ownerUserId, accountId);
    }

    @Transactional(readOnly = true)
    public List<InstrumentRow> searchInstruments(String market, String query, int limit) {
        return store.searchInstruments(market, query, limit);
    }

    /** 거래 목록에 보여 줄 종목 정보. */
    @Transactional(readOnly = true)
    public java.util.Map<UUID, InstrumentRow> instrumentsOf(java.util.Collection<EntryRow> entries) {
        Set<UUID> ids = new LinkedHashSet<>();
        for (EntryRow entry : entries) {
            if (entry.line().instrumentId() != null) {
                ids.add(entry.line().instrumentId());
            }
        }
        java.util.Map<UUID, InstrumentRow> byId = new java.util.HashMap<>();
        store.findInstruments(ids).forEach(row -> byId.put(row.id(), row));
        return byId;
    }

    /**
     * 보유 캐시를 원장과 비교하고, 다르거나 없으면 원장으로 다시 만든다 (INV-09, ARCH 12.2).
     * 야간 정리 작업과 테스트가 쓴다.
     *
     * @return 고친 슬롯 수
     */
    @Transactional
    public int verifyAndRebuildHoldings(UUID ownerUserId, UUID accountId) {
        AccountRow account = store.lockAccount(accountId, ownerUserId).orElseThrow(AssetAccountService::notFound);
        List<UUID> repaired = new ArrayList<>();
        for (LedgerStore.SlotRef slot : store.slotsOfAccount(account.id())) {
            BigDecimal quantity;
            BigDecimal averageCost = null;
            LocalDate last;
            if (slot.kind() == SlotKind.SECURITY) {
                SecurityHolding holding =
                        LedgerMath.foldSecurity(store.currentSecurityLines(account.id(), slot.instrumentId()));
                quantity = holding.quantity();
                averageCost = holding.averageCost();
                last = holding.lastEntryDate();
            } else {
                CashHolding holding = LedgerMath.foldCash(store.currentCashLines(account.id(), slot.currency()));
                quantity = holding.amount();
                last = holding.lastEntryDate();
            }
            BigDecimal cached = store.cachedQuantity(slot.assetSlotId()).orElse(null);
            if (cached == null || cached.compareTo(quantity) != 0) {
                repaired.add(slot.assetSlotId());
            }
            store.upsertHolding(slot.assetSlotId(), quantity, averageCost, account.ledgerGeneration(), last);
        }
        if (!repaired.isEmpty()) {
            // 틀린 보유로 만든 평가·라벨이 남지 않게 다시 계산한다.
            recalculations.forSlots(repaired, ownerUserId);
            badges.requestRebuild(ownerUserId);
        }
        return repaired.size();
    }

    // --- 내부 ---

    private AccountRow lockWritableAccount(UUID ownerUserId, UUID accountId) {
        if (accountId == null) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "계좌를 선택해 주세요.", Map.of("field", "accountId"));
        }
        AccountRow account = store.lockAccount(accountId, ownerUserId).orElseThrow(AssetAccountService::notFound);
        requireActive(account);
        return account;
    }

    private static void requireActive(AccountRow account) {
        if (account.status() != AssetAccountStatus.ACTIVE) {
            throw new DomainException(
                    ErrorCode.ACCOUNT_ARCHIVED, "보관된 계좌에는 거래를 입력할 수 없습니다. 보관을 해제한 뒤 다시 시도해 주세요.");
        }
    }

    /**
     * 입력을 검증하고 저장할 내용으로 만든다. ADJUSTMENT는 "지금 보유"와 맞출 값의 차이를 계산해 담는다.
     *
     * @param replaced 정정이면 바뀌기 전 내용. 같은 슬롯의 ADJUSTMENT를 고칠 때 이전 차이를 빼고 계산한다.
     */
    private LedgerLine prepare(AccountRow account, TransactionInput input, LedgerLine replaced) {
        LedgerLine raw = input.line();
        boolean affectsCash = input.affectsCash() != null ? input.affectsCash() : account.tradeAffectsCashDefault();
        if (raw == null || raw.type() == null) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "거래 유형을 선택해 주세요.", Map.of("field", "entryType"));
        }
        InstrumentRow instrument = raw.instrumentId() == null
                ? null
                : store.findInstrument(raw.instrumentId())
                        .orElseThrow(() -> new DomainException(
                                ErrorCode.INVALID_REQUEST, "종목을 찾을 수 없습니다.", Map.of("field", "instrumentId")));
        LedgerLine line = normalize(raw, affectsCash);
        LedgerMath.validateInput(
                line,
                instrument != null && instrument.fractionalAllowed(),
                instrument == null ? null : instrument.currency(),
                LocalDate.now(clock.withZone(SERVICE_ZONE)));

        if (line.type() != EntryType.ADJUSTMENT) {
            return line;
        }
        BigDecimal current;
        BigDecimal previousDelta = BigDecimal.ZERO;
        if (line.instrumentId() != null) {
            current = LedgerMath.foldSecurity(store.currentSecurityLines(account.id(), line.instrumentId()))
                    .quantity();
            if (replaced != null && line.instrumentId().equals(replaced.instrumentId())) {
                previousDelta = LedgerMath.securityDelta(replaced);
            }
        } else {
            current = LedgerMath.foldCash(store.currentCashLines(account.id(), line.currency())).amount();
            if (replaced != null && replaced.currency().equals(line.currency())) {
                previousDelta = LedgerMath.cashDelta(replaced);
            }
        }
        BigDecimal delta = line.adjustmentTarget().subtract(current.subtract(previousDelta));
        return line.withAdjustmentDelta(DecimalPolicy.toAmountScale(delta));
    }

    /** 유형에 해당하지 않는 항목은 저장하지 않는다(예: CASH_IN의 수량). */
    private static LedgerLine normalize(LedgerLine raw, boolean affectsCash) {
        EntryType type = raw.type();
        boolean trade = type.quantityRequired();
        String note = raw.note() == null || raw.note().isBlank() ? null : raw.note().strip();
        return new LedgerLine(
                type,
                raw.tradeDate(),
                raw.instrumentId(),
                raw.currency(),
                trade ? raw.quantity() : null,
                trade ? raw.unitPrice() : null,
                type == EntryType.BUY || type == EntryType.SELL ? raw.feeAmount() : null,
                type == EntryType.BUY || type == EntryType.SELL ? raw.taxAmount() : null,
                type.cashAmountRequired() ? raw.cashAmount() : null,
                (type == EntryType.BUY || type == EntryType.SELL) && affectsCash,
                type == EntryType.ADJUSTMENT ? raw.adjustmentTarget() : null,
                note);
    }

    private TransactionResult finish(
            UUID ownerUserId, AccountRow account, UUID entryId, Set<Slot> affected, List<Reduction> reductions) {
        Set<UUID> unusedReductions = new LinkedHashSet<>();
        reductions.forEach(reduction -> unusedReductions.add(reduction.allocationId()));
        long generation = store.bumpLedgerGeneration(account.id());
        Map<Slot, UUID> slots = ensureSlots(ownerUserId, account, affected);
        shares.lockPortfolios(ownerUserId, slots.values());
        List<UUID> slotIds = new ArrayList<>();
        for (Slot slot : affected) {
            UUID slotId = slots.get(slot);
            BigDecimal before = store.cachedQuantity(slotId).orElse(BigDecimal.ZERO);
            BigDecimal after;
            if (slot.kind() == SlotKind.SECURITY) {
                SecurityHolding holding =
                        LedgerMath.foldSecurity(store.currentSecurityLines(account.id(), slot.instrumentId()));
                after = holding.quantity();
                LedgerMath.requireNonNegativeQuantity(after);
                store.upsertHolding(
                        slotId, holding.quantity(), holding.averageCost(), generation, holding.lastEntryDate());
            } else {
                CashHolding holding = LedgerMath.foldCash(store.currentCashLines(account.id(), slot.currency()));
                after = holding.amount();
                LedgerMath.requireNoCashShortfall(before, after, slot.currency());
                store.upsertHolding(slotId, holding.amount(), null, generation, holding.lastEntryDate());
            }
            unusedReductions.removeAll(shares.afterChange(ownerUserId, slotId, before, after, reductions));
            slotIds.add(slotId);
        }
        if (!unusedReductions.isEmpty()) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "이 거래로 줄어드는 배정이 아닙니다. 목록을 다시 확인해 주세요.",
                    Map.of("field", "allocationReductions"));
        }
        // 바뀐 슬롯이 배정된 포트폴리오의 재계산 요청을 같은 트랜잭션에 저장한다 (SPEC 9장).
        recalculations.forSlots(slotIds, ownerUserId);
        // 보유가 바뀌었으니 라벨도 다시 계산한다(공개를 켠 사용자만). 그때까지 이전 라벨은 응답에서 빠진다.
        badges.requestRebuild(ownerUserId);
        EntryRow entry = store.findEntry(entryId, ownerUserId).orElseThrow();
        List<HoldingRow> changed = store.holdings(ownerUserId, account.id()).stream()
                .filter(holding -> slotIds.contains(holding.assetSlotId()))
                .toList();
        return new TransactionResult(entry, changed);
    }

    private Map<Slot, UUID> ensureSlots(UUID ownerUserId, AccountRow account, Set<Slot> affected) {
        Map<Slot, UUID> slots = new LinkedHashMap<>();
        for (Slot slot : affected) {
            slots.put(slot, store.ensureSlot(
                    ownerUserId, account.id(), slot.kind(), slot.instrumentId(), slot.currency(), clock.instant()));
        }
        return slots;
    }

    private static Set<Slot> slotsOf(LedgerLine line) {
        Set<Slot> slots = new LinkedHashSet<>();
        if (touchesSecurity(line)) {
            slots.add(new Slot(SlotKind.SECURITY, line.instrumentId(), null));
        }
        if (touchesCash(line)) {
            slots.add(new Slot(SlotKind.CASH, null, line.currency()));
        }
        return slots;
    }

    private static boolean touchesSecurity(LedgerLine line) {
        return line.instrumentId() != null
                && (line.type().quantityRequired() || line.type() == EntryType.ADJUSTMENT);
    }

    private static boolean touchesCash(LedgerLine line) {
        return switch (line.type()) {
            case BUY, SELL -> line.affectsCash();
            case CASH_IN, CASH_OUT, DIVIDEND, FEE, TAX -> true;
            case ADJUSTMENT -> line.instrumentId() == null;
            case OPENING_POSITION -> false;
        };
    }

    private static DomainException versionConflict() {
        return new DomainException(
                ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
    }
}
