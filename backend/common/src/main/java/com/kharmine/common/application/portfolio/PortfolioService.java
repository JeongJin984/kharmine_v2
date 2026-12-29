package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.portfolio.PortfolioEvaluator.Evaluation;
import com.kharmine.common.application.portfolio.PortfolioStore.AllocationRow;
import com.kharmine.common.application.portfolio.PortfolioStore.DraftRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioStatus;
import com.kharmine.common.application.portfolio.PortfolioStore.SlotAllocation;
import com.kharmine.common.application.portfolio.PortfolioStore.SlotRow;
import com.kharmine.common.application.portfolio.SnapshotStore.SnapshotRow;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.LedgerMath;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.numeric.DecimalPolicy;
import com.kharmine.common.domain.portfolio.PlanTargets;
import com.kharmine.common.domain.portfolio.PortfolioValuation;
import com.kharmine.common.domain.portfolio.TargetKey;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 포트폴리오와 배정 (SPEC 7장, ARCH 12.4).
 *
 * <p>잠금 순서는 항상 계좌 → 포트폴리오(ID 순) → 슬롯(ID 순)이다. 계좌 보관·삭제도 같은 순서를 쓴다.
 */
@Service
public class PortfolioService {

    public static final int MAX_ACTIVE_PORTFOLIOS = 20;
    public static final int MAX_SLOTS_PER_REQUEST = 200;

    /** 새 초안의 본문 뼈대 (SPEC 8장 템플릿 섹션). */
    public static final String THESIS_TEMPLATE = """
            ## 투자 목적

            ## 핵심 가설

            ## 확인된 사실과 출처

            ## 종목별 편입 이유와 목표 비중의 근거

            ## 가설이 틀렸다고 판단할 조건

            ## 주요 위험과 대안적 설명

            ## 다음 점검일

            ## 변경 사유
            """;

    /** 화면에 보일 항목 이름. 종목이면 종목 정보, 현금이면 통화만 있다. */
    public record ItemLabel(TargetKey key, String symbol, String name, String market, String currency) {
    }

    /**
     * @param snapshotId 지금 값과 같은 입력으로 저장된 최신 스냅샷. 아직 없으면 null
     * @param accountKinds 담긴 자산의 계좌 구분. 비어 있으면 아직 정해지지 않았다
     * @param recalculationPending 입력이 바뀌었는데 worker가 아직 새 스냅샷을 만들지 않았으면 true
     */
    public record PortfolioView(
            PortfolioRow portfolio,
            Set<AssetAccountKind> accountKinds,
            Evaluation evaluation,
            UUID snapshotId,
            boolean recalculationPending,
            Map<TargetKey, ItemLabel> labels) {
    }

    /** 배정할 자산과 수량. {@code quantity}가 null이면 전량. */
    public record SlotShare(UUID assetSlotId, BigDecimal quantity) {
    }

    /**
     * 한 계좌에서 담는 몫을 바꾸면 어떻게 되는지. 저장하지 않는다.
     *
     * @param allocationId 지금 이 포트폴리오의 배정. 없으면 null
     * @param whole 지금 전량 배정인지
     * @param unallocated 이 계좌에서 더 담을 수 있는 수량
     * @param decrease 줄이는 수량. 매도·출금할 수량이다
     * @param shortfall 보유로 채울 수 없어 더 사거나 입금해야 하는 수량
     */
    public record ShareChange(
            UUID allocationId, boolean whole, BigDecimal current, BigDecimal held, BigDecimal unallocated,
            BigDecimal increase, BigDecimal decrease, BigDecimal shortfall) {
    }

    public record AllocationView(AllocationRow allocation, SlotRow slot, ItemLabel label, String accountName) {
    }

    private final PortfolioStore store;
    private final SnapshotStore snapshots;
    private final LedgerStore ledger;
    private final PortfolioEvaluator evaluator;
    private final RecalculationRequests recalculations;
    private final Ids ids;
    private final Clock clock;

    public PortfolioService(
            PortfolioStore store,
            SnapshotStore snapshots,
            LedgerStore ledger,
            PortfolioEvaluator evaluator,
            RecalculationRequests recalculations,
            Ids ids,
            Clock clock) {
        this.store = store;
        this.snapshots = snapshots;
        this.ledger = ledger;
        this.evaluator = evaluator;
        this.recalculations = recalculations;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 포트폴리오 ---

    @Transactional
    public PortfolioRow create(UUID ownerUserId, String name, String description) {
        String cleanName = name(name);
        String cleanDescription = description(description);
        // 한도 확인과 생성 사이에 다른 요청이 끼어들지 못하게 사용자 행을 잠근다.
        ledger.lockOwner(ownerUserId);
        if (store.countNotArchived(ownerUserId) >= MAX_ACTIVE_PORTFOLIOS) {
            throw new DomainException(
                    ErrorCode.PORTFOLIO_LIMIT_EXCEEDED,
                    "포트폴리오는 " + MAX_ACTIVE_PORTFOLIOS + "개까지 만들 수 있습니다.",
                    Map.of("limit", Integer.toString(MAX_ACTIVE_PORTFOLIOS)));
        }
        Instant now = clock.instant();
        PortfolioRow portfolio = new PortfolioRow(
                ids.next(), ownerUserId, cleanName, cleanDescription, PortfolioStatus.DRAFT, null, null, 0, false,
                0, now);
        store.insertPortfolio(portfolio);
        // 버전 0의 빈 초안을 함께 만든다.
        store.insertDraft(new DraftRow(
                portfolio.id(), null, "[]", null, null, THESIS_TEMPLATE, null, PlanTargets.DEFAULT_TOLERANCE_PP,
                false, 0, now));
        recalculations.forPortfolio(portfolio.id(), ownerUserId);
        return portfolio;
    }

    @Transactional(readOnly = true)
    public List<PortfolioView> list(UUID ownerUserId) {
        List<PortfolioView> views = new ArrayList<>();
        for (PortfolioRow portfolio : store.listPortfolios(ownerUserId)) {
            views.add(view(portfolio));
        }
        return views;
    }

    @Transactional(readOnly = true)
    public PortfolioView get(UUID ownerUserId, UUID portfolioId) {
        return view(require(ownerUserId, portfolioId));
    }

    /** 평가 없이 목록만. 금액이 필요 없는 곳에서 쓴다. */
    @Transactional(readOnly = true)
    public List<PortfolioRow> rows(UUID ownerUserId) {
        return store.listPortfolios(ownerUserId);
    }

    @Transactional(readOnly = true)
    public PortfolioRow row(UUID ownerUserId, UUID portfolioId) {
        return require(ownerUserId, portfolioId);
    }

    /**
     * 이름·설명을 바꾸거나 보관한다. 계획 버전은 만들지 않는다.
     *
     * @param changes {@code name}, {@code description}, {@code status}(ARCHIVED만)
     */
    @Transactional
    public PortfolioRow update(UUID ownerUserId, UUID portfolioId, int expectedVersion, Map<String, Object> changes) {
        for (String key : changes.keySet()) {
            if (!Set.of("name", "description", "status").contains(key)) {
                throw invalid(key, "바꿀 수 없는 항목입니다.");
            }
        }
        PortfolioRow current = store.lockPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
        if (current.version() != expectedVersion) {
            throw versionConflict();
        }
        requireNotArchived(current);

        PortfolioStatus status = current.status();
        if (changes.containsKey("status")) {
            if (!"ARCHIVED".equals(changes.get("status"))) {
                // P0에는 복원이 없다.
                throw invalid("status", "상태는 ARCHIVED로만 바꿀 수 있습니다.");
            }
            status = PortfolioStatus.ARCHIVED;
        }
        String name = changes.containsKey("name") ? name(text(changes.get("name"), "name")) : current.name();
        String description = changes.containsKey("description")
                ? description(text(changes.get("description"), "description"))
                : current.description();
        Instant now = clock.instant();
        if (!store.updatePortfolio(portfolioId, name, description, status, expectedVersion, now)) {
            throw versionConflict();
        }
        if (status == PortfolioStatus.ARCHIVED) {
            // 보관하면 배정을 모두 끝낸다. 이력은 남는다.
            store.endAllocationsOfPortfolio(portfolioId, now);
            store.bumpStateGeneration(portfolioId);
            recalculations.forPortfolio(portfolioId, ownerUserId);
        }
        return store.findPortfolio(portfolioId, ownerUserId).orElseThrow();
    }

    // --- 배정 ---

    @Transactional(readOnly = true)
    public List<AllocationView> allocations(UUID ownerUserId, UUID portfolioId, boolean activeOnly) {
        require(ownerUserId, portfolioId);
        Map<UUID, String> accountNames = new HashMap<>();
        ledger.listAccounts(ownerUserId, null).forEach(account -> accountNames.put(account.id(), account.name()));
        List<AllocationRow> allocations = store.allocations(portfolioId, activeOnly);
        // 슬롯과 종목 이름은 한 번에 읽는다(행마다 조회하지 않는다).
        Map<UUID, SlotRow> slots = new HashMap<>();
        store.findSlots(allocations.stream().map(AllocationRow::assetSlotId).distinct().toList(), ownerUserId)
                .forEach(slot -> slots.put(slot.id(), slot));
        Map<TargetKey, ItemLabel> labels = labels(slots.values().stream().map(PortfolioService::keyOf).toList());
        List<AllocationView> views = new ArrayList<>();
        for (AllocationRow allocation : allocations) {
            SlotRow slot = Optional.ofNullable(slots.get(allocation.assetSlotId())).orElseThrow();
            views.add(new AllocationView(
                    allocation, slot, labels.get(keyOf(slot)), accountNames.get(slot.accountId())));
        }
        return views;
    }

    /**
     * 여러 슬롯을 한 번에 배정한다(전부 되거나 전부 안 된다). 수량을 정하지 않으면 전량이다.
     * 전량은 다른 배정이 없는 슬롯에만, 일부는 전량 배정이 없고 미배정 수량이 충분한 슬롯에만 된다.
     * 다른 배정을 조용히 빼앗지 않는다(409 ALLOCATION_CONFLICT, 422 ALLOCATION_EXCEEDED).
     * 실물 계좌와 가상 계좌의 자산을 섞지 않는다(409 ACCOUNT_KIND_MISMATCH).
     */
    @Transactional
    public List<AllocationRow> allocate(UUID ownerUserId, UUID portfolioId, List<SlotShare> shares) {
        List<UUID> assetSlotIds = shares.stream().map(SlotShare::assetSlotId).toList();
        if (assetSlotIds.isEmpty() || assetSlotIds.size() > MAX_SLOTS_PER_REQUEST) {
            throw invalid("assetSlotIds", "배정할 자산을 1~" + MAX_SLOTS_PER_REQUEST + "개 골라 주세요.");
        }
        Set<UUID> slotIds = new TreeSet<>(assetSlotIds);
        if (slotIds.size() != assetSlotIds.size()) {
            throw invalid("assetSlotIds", "같은 자산을 두 번 넣을 수 없습니다.");
        }
        lockAccountsOf(ownerUserId, slotIds);
        PortfolioRow portfolio = store.lockPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
        requireNotArchived(portfolio);

        Instant now = clock.instant();
        Map<UUID, BigDecimal> quantities = new HashMap<>();
        shares.forEach(share -> quantities.put(share.assetSlotId(), share.quantity()));
        List<UUID> created = new ArrayList<>();
        for (UUID slotId : slotIds) {
            BigDecimal quantity = quantities.get(slotId);
            SlotRow slot = store.lockSlot(slotId, ownerUserId).orElseThrow(PortfolioService::notFound);
            requireActiveAccount(slot);
            AccountKinds.requireSame(store, portfolioId, slot);
            List<AllocationRow> existing = store.activeAllocationsOfSlot(slotId);
            existing.stream()
                    .filter(row -> quantity == null || row.quantity() == null || row.portfolioId().equals(portfolioId))
                    .findFirst()
                    .ifPresent(row -> {
                        throw allocationConflict(slotId, row);
                    });
            requireAvailable(slot, quantity, existing);
            UUID allocationId = ids.next();
            try {
                // 가진 자산은 자산의 평균 단가로 담는다 (ADR 0024).
                store.insertAllocation(
                        allocationId, ownerUserId, portfolioId, slotId, quantity,
                        store.holdingAverageCost(slotId).orElse(null), now);
            } catch (DuplicateKeyException e) {
                // 고유 제약(슬롯당 전량 배정 1개, 포트폴리오당 1개)이 마지막 방어선이다.
                throw allocationConflict(slotId, null);
            }
            created.add(allocationId);
        }
        store.bumpStateGeneration(portfolioId);
        recalculations.forPortfolio(portfolioId, ownerUserId);
        return created.stream().map(id -> store.findAllocation(id, ownerUserId).orElseThrow()).toList();
    }

    /** 이 계좌의 몫을 {@code quantity}로 바꾸면 얼마를 더 담고, 줄이고, 모자라는지 알려 준다. 0이면 모두 줄인다. */
    @Transactional(readOnly = true)
    public ShareChange previewShare(UUID ownerUserId, UUID portfolioId, UUID assetSlotId, BigDecimal quantity) {
        requireNotArchived(store.findPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound));
        SlotRow slot = store.findSlot(assetSlotId, ownerUserId).orElseThrow(PortfolioService::notFound);
        requireActiveAccount(slot);
        if (quantity == null || quantity.signum() < 0) {
            throw invalid("quantity", "수량은 0 이상이어야 합니다.");
        }
        requireShareScale(slot, quantity);
        BigDecimal held = store.holdingQuantity(slot.id());
        SlotAllocation mine = null;
        BigDecimal others = BigDecimal.ZERO;
        for (SlotAllocation row : store.activeAllocationsOfOwner(ownerUserId)) {
            if (!row.assetSlotId().equals(slot.id())) {
                continue;
            }
            if (row.portfolioId().equals(portfolioId)) {
                mine = row;
            } else {
                others = others.add(row.quantity() == null ? held : row.quantity());
            }
        }
        boolean whole = mine != null && mine.quantity() == null;
        BigDecimal current = mine == null ? BigDecimal.ZERO : whole ? held : mine.quantity();
        BigDecimal available = held.subtract(others).max(BigDecimal.ZERO);
        return new ShareChange(
                mine == null ? null : mine.allocationId(), whole, current, held,
                available.subtract(current).max(BigDecimal.ZERO),
                quantity.subtract(current).max(BigDecimal.ZERO), current.subtract(quantity).max(BigDecimal.ZERO),
                quantity.subtract(available).max(BigDecimal.ZERO));
    }

    /** 배정 수량을 바꾼다. {@code quantity}가 null이면 전량으로 바꾼다. 이전 배정은 이력으로 남는다. */
    @Transactional
    public AllocationRow resize(UUID ownerUserId, UUID allocationId, int expectedVersion, BigDecimal quantity) {
        AllocationRow seen = store.findAllocation(allocationId, ownerUserId).orElseThrow(PortfolioService::notFound);
        lockAccountsOf(ownerUserId, Set.of(seen.assetSlotId()));
        requireNotArchived(
                store.lockPortfolio(seen.portfolioId(), ownerUserId).orElseThrow(PortfolioService::notFound));
        SlotRow slot = store.lockSlot(seen.assetSlotId(), ownerUserId).orElseThrow(PortfolioService::notFound);
        requireActiveAccount(slot);
        List<AllocationRow> active = store.activeAllocationsOfSlot(slot.id());
        if (active.stream().noneMatch(row -> row.id().equals(allocationId) && row.version() == expectedVersion)) {
            throw versionConflict();
        }
        List<AllocationRow> others = active.stream()
                .filter(row -> !row.id().equals(allocationId))
                .toList();
        if (quantity == null && !others.isEmpty()) {
            throw allocationConflict(slot.id(), others.get(0));
        }
        requireAvailable(slot, quantity, others);
        Instant now = clock.instant();
        if (!store.endAllocation(allocationId, expectedVersion, now)) {
            throw versionConflict();
        }
        UUID newId = ids.next();
        // 늘린 만큼만 자산의 평균 단가로 담는다. 줄이면 담은 단가는 그대로다.
        BigDecimal held = store.lockHoldingQuantity(slot.id());
        BigDecimal from = seen.quantity() == null ? held : seen.quantity();
        BigDecimal added = (quantity == null ? held : quantity).subtract(from);
        BigDecimal averageCost = LedgerMath.mixCost(
                from, seen.averageCost(), added, store.holdingAverageCost(slot.id()).orElse(null));
        store.insertAllocation(newId, ownerUserId, seen.portfolioId(), slot.id(), quantity, averageCost, now);
        store.bumpStateGeneration(seen.portfolioId());
        recalculations.forPortfolio(seen.portfolioId(), ownerUserId);
        return store.findAllocation(newId, ownerUserId).orElseThrow();
    }

    /**
     * 활성 배정을 본인의 다른 포트폴리오로 옮긴다(배정한 수량 그대로). 옮길 곳에 같은 자산의 일부 배정이 있으면 합친다.
     * 이전 배정은 이력으로 남는다. 원장은 바뀌지 않는다.
     */
    @Transactional
    public AllocationRow move(UUID ownerUserId, UUID allocationId, int expectedVersion, UUID targetPortfolioId) {
        if (targetPortfolioId == null) {
            throw invalid("portfolioId", "옮길 포트폴리오를 지정해 주세요.");
        }
        AllocationRow seen = store.findAllocation(allocationId, ownerUserId).orElseThrow(PortfolioService::notFound);
        if (seen.portfolioId().equals(targetPortfolioId)) {
            throw invalid("portfolioId", "이미 그 포트폴리오에 배정돼 있습니다.");
        }
        lockAccountsOf(ownerUserId, Set.of(seen.assetSlotId()));
        // 두 포트폴리오를 ID 순서로 잠근다.
        for (UUID id : new TreeSet<>(List.of(seen.portfolioId(), targetPortfolioId))) {
            PortfolioRow portfolio = store.lockPortfolio(id, ownerUserId).orElseThrow(PortfolioService::notFound);
            if (id.equals(targetPortfolioId)) {
                requireNotArchived(portfolio);
            }
        }
        SlotRow slot = store.lockSlot(seen.assetSlotId(), ownerUserId).orElseThrow(PortfolioService::notFound);
        requireActiveAccount(slot);
        AccountKinds.requireSame(store, targetPortfolioId, slot);

        Instant now = clock.instant();
        BigDecimal quantity = seen.quantity();
        // 옮기는 것도 새 배정이다. 옮긴 몫은 자산의 평균 단가로 담는다.
        BigDecimal averageCost = store.holdingAverageCost(seen.assetSlotId()).orElse(null);
        for (AllocationRow row : store.activeAllocationsOfSlot(seen.assetSlotId())) {
            if (row.portfolioId().equals(targetPortfolioId) && quantity != null) {
                averageCost = LedgerMath.mixCost(row.quantity(), row.averageCost(), quantity, averageCost);
                quantity = quantity.add(row.quantity());
                store.endAllocation(row.id(), row.version(), now);
            }
        }
        if (!store.endAllocation(allocationId, expectedVersion, now)) {
            throw versionConflict();
        }
        UUID newId = ids.next();
        try {
            store.insertAllocation(newId, ownerUserId, targetPortfolioId, seen.assetSlotId(), quantity, averageCost, now);
        } catch (DuplicateKeyException e) {
            throw allocationConflict(seen.assetSlotId(), null);
        }
        store.bumpStateGeneration(seen.portfolioId());
        store.bumpStateGeneration(targetPortfolioId);
        recalculations.forPortfolios(List.of(seen.portfolioId(), targetPortfolioId), ownerUserId);
        return store.findAllocation(newId, ownerUserId).orElseThrow();
    }

    /** 활성 배정을 끝낸다(해제). 원장은 바뀌지 않는다. */
    @Transactional
    public void end(UUID ownerUserId, UUID allocationId, int expectedVersion) {
        AllocationRow seen = store.findAllocation(allocationId, ownerUserId).orElseThrow(PortfolioService::notFound);
        // 거래가 같은 배정을 줄이는 중이면 끝날 때까지 기다린다(계좌 → 포트폴리오 → 배정 순서).
        lockAccountsOf(ownerUserId, Set.of(seen.assetSlotId()));
        store.lockPortfolio(seen.portfolioId(), ownerUserId).orElseThrow(PortfolioService::notFound);
        if (!store.endAllocation(allocationId, expectedVersion, clock.instant())) {
            throw versionConflict();
        }
        store.bumpStateGeneration(seen.portfolioId());
        recalculations.forPortfolio(seen.portfolioId(), ownerUserId);
    }

    public AllocationRow allocation(UUID ownerUserId, UUID allocationId) {
        return store.findAllocation(allocationId, ownerUserId).orElseThrow(PortfolioService::notFound);
    }

    // --- 내부 ---

    private PortfolioView view(PortfolioRow portfolio) {
        Evaluation evaluation = evaluator.prepare(portfolio);
        Optional<SnapshotRow> current = portfolio.currentSnapshotId() == null
                ? Optional.empty()
                : snapshots.findSnapshot(portfolio.currentSnapshotId(), portfolio.id());
        boolean upToDate = current.isPresent()
                && current.get().inputHash().equals(evaluation.inputHash())
                && java.util.Objects.equals(
                        current.get().planVersionId(), evaluation.plan() == null ? null : evaluation.plan().id());
        Map<TargetKey, ItemLabel> labels =
                labels(evaluation.result().items().stream().map(PortfolioValuation.Item::key).toList());
        return new PortfolioView(
                portfolio, store.accountKinds(portfolio.id()), evaluation, upToDate ? current.get().id() : null, !upToDate, labels);
    }

    /** 항목 키를 화면 이름으로 바꾼다(종목은 한 번에 읽는다). 상장이 끝난 종목도 자산·거래 목록처럼 이름을 보여 준다. */
    public Map<TargetKey, ItemLabel> labels(Collection<TargetKey> keys) {
        Map<UUID, InstrumentRow> instruments = new HashMap<>();
        ledger.findInstruments(keys.stream()
                        .filter(key -> key.kind() == SlotKind.SECURITY)
                        .map(TargetKey::instrumentId)
                        .distinct()
                        .toList())
                .forEach(row -> instruments.put(row.id(), row));
        Map<TargetKey, ItemLabel> labels = new LinkedHashMap<>();
        for (TargetKey key : keys) {
            InstrumentRow row = key.kind() == SlotKind.CASH ? null : instruments.get(key.instrumentId());
            labels.put(key, row == null
                    ? new ItemLabel(key, null, null, null, key.kind() == SlotKind.CASH ? key.currency() : null)
                    : new ItemLabel(key, row.symbol(), row.name(), row.venueMic(), row.currency()));
        }
        return labels;
    }

    /** 일부 배정이면 수량 형식과 남은 수량을 확인한다. 계좌 행을 잠근 뒤에 부른다. */
    private void requireShareScale(SlotRow slot, BigDecimal quantity) {
        int scale = quantity.stripTrailingZeros().scale();
        if (scale > DecimalPolicy.AMOUNT_SCALE) {
            throw invalid("quantity", "배정할 수량은 0보다 크고 소수점 아래 10자리까지여야 합니다.");
        }
        boolean wholeOnly = slot.kind() == SlotKind.SECURITY
                && !ledger.findInstrument(slot.instrumentId()).orElseThrow(PortfolioService::notFound).fractionalAllowed();
        if (wholeOnly && scale > 0) {
            throw invalid("quantity", "이 종목은 소수 수량으로 배정할 수 없습니다.");
        }
    }

    private void requireAvailable(SlotRow slot, BigDecimal quantity, List<AllocationRow> others) {
        if (quantity == null) {
            return;
        }
        if (quantity.signum() <= 0) {
            throw invalid("quantity", "배정할 수량은 0보다 크고 소수점 아래 10자리까지여야 합니다.");
        }
        requireShareScale(slot, quantity);
        BigDecimal available = store.lockHoldingQuantity(slot.id())
                .subtract(AllocationShares.sum(others.stream().map(AllocationRow::quantity).toList()))
                .max(BigDecimal.ZERO);
        if (quantity.compareTo(available) > 0) {
            throw new DomainException(
                    ErrorCode.ALLOCATION_EXCEEDED, "배정하지 않고 남은 수량보다 많이 배정할 수 없습니다.",
                    Map.of("assetSlotId", slot.id().toString(), "available", available.toPlainString(),
                            "shortfall", quantity.subtract(available).toPlainString()));
        }
    }

    private void lockAccountsOf(UUID ownerUserId, Set<UUID> slotIds) {
        Set<UUID> accountIds = new TreeSet<>();
        for (UUID slotId : slotIds) {
            accountIds.add(store.findSlot(slotId, ownerUserId).orElseThrow(PortfolioService::notFound).accountId());
        }
        for (UUID accountId : accountIds) {
            ledger.lockAccount(accountId, ownerUserId).orElseThrow(PortfolioService::notFound);
        }
    }

    private PortfolioRow require(UUID ownerUserId, UUID portfolioId) {
        // 소유자 조건으로 찾는다. 남의 것은 404.
        return store.findPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
    }

    static TargetKey keyOf(SlotRow slot) {
        return slot.kind() == SlotKind.SECURITY
                ? TargetKey.security(slot.instrumentId())
                : TargetKey.cash(slot.currency());
    }

    static void requireNotArchived(PortfolioRow portfolio) {
        if (portfolio.status() == PortfolioStatus.ARCHIVED) {
            throw new DomainException(ErrorCode.PORTFOLIO_ARCHIVED, "보관된 포트폴리오는 바꿀 수 없습니다.");
        }
    }

    private static void requireActiveAccount(SlotRow slot) {
        if (!slot.accountActive()) {
            throw new DomainException(ErrorCode.ACCOUNT_ARCHIVED, "보관된 계좌의 자산은 배정할 수 없습니다.");
        }
    }

    private static DomainException allocationConflict(UUID slotId, AllocationRow existing) {
        Map<String, String> details = new HashMap<>();
        details.put("assetSlotId", slotId.toString());
        if (existing != null) {
            // 본인 자원이므로 어느 포트폴리오에 있는지 알려 준다(이동 확인 화면).
            details.put("allocationId", existing.id().toString());
            details.put("portfolioId", existing.portfolioId().toString());
        }
        return new DomainException(ErrorCode.ALLOCATION_CONFLICT, "이미 배정된 자산입니다. 그 배정을 옮기거나 수량을 바꿔 주세요.", details);
    }

    private static String name(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 60) {
            throw invalid("name", "이름은 1~60자로 입력해 주세요.");
        }
        return value;
    }

    private static String description(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.strip();
        if (value.codePointCount(0, value.length()) > 500) {
            throw invalid("description", "설명은 500자까지 입력할 수 있습니다.");
        }
        return value;
    }

    private static String text(Object value, String field) {
        if (value != null && !(value instanceof String)) {
            throw invalid(field, "글자로 입력해 주세요.");
        }
        return (String) value;
    }

    static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    static DomainException versionConflict() {
        return new DomainException(
                ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
    }

    static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
