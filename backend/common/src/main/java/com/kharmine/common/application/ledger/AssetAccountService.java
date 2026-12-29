package com.kharmine.common.application.ledger;

import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.ledger.LedgerStore.HoldingRow;
import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.application.portfolio.RecalculationRequests;
import com.kharmine.common.application.portfolio.SnapshotStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기록용 계좌 (SPEC 6장). 실제 증권계좌와 연결되지 않는다. 소유자는 항상 인증 주체에서 온다.
 * 남의 계좌는 없는 것과 같게 404로 답한다.
 */
@Service
public class AssetAccountService {

    public static final int MAX_ACTIVE_ACCOUNTS = 20;
    private static final Set<String> PATCHABLE =
            Set.of("name", "institutionLabel", "memo", "tradeAffectsCashDefault", "status");

    public record AccountDetail(AccountRow account, List<HoldingRow> holdings, LocalDate lastEntryDate) {
    }

    private final LedgerStore store;
    private final PortfolioStore portfolios;
    private final SnapshotStore snapshots;
    private final RecalculationRequests recalculations;
    private final BadgeService badges;
    private final Ids ids;
    private final Clock clock;

    public AssetAccountService(
            LedgerStore store,
            PortfolioStore portfolios,
            SnapshotStore snapshots,
            RecalculationRequests recalculations,
            BadgeService badges,
            Ids ids,
            Clock clock) {
        this.store = store;
        this.portfolios = portfolios;
        this.snapshots = snapshots;
        this.recalculations = recalculations;
        this.badges = badges;
        this.ids = ids;
        this.clock = clock;
    }

    /** 사용자가 직접 만드는 가상 계좌. */
    @Transactional
    public AccountRow create(
            UUID ownerUserId, String name, String institutionLabel, String memo, Boolean tradeAffectsCashDefault) {
        return create(ownerUserId, name, institutionLabel, memo, tradeAffectsCashDefault, AssetAccountKind.VIRTUAL);
    }

    /** 구분은 만들 때 정해지고 바뀌지 않는다. REAL은 증권사에서 불러올 때만 쓴다. */
    @Transactional
    public AccountRow create(
            UUID ownerUserId, String name, String institutionLabel, String memo, Boolean tradeAffectsCashDefault,
            AssetAccountKind kind) {
        store.lockOwner(ownerUserId);
        requireRoomForActiveAccount(ownerUserId);
        AccountRow account = new AccountRow(
                ids.next(),
                ownerUserId,
                name(name),
                optional(institutionLabel, 60, "institutionLabel", "기관명은 60자까지 입력할 수 있습니다."),
                optional(memo, 200, "memo", "메모는 200자까지 입력할 수 있습니다."),
                tradeAffectsCashDefault == null || tradeAffectsCashDefault,
                AssetAccountStatus.ACTIVE,
                kind,
                0,
                0,
                clock.instant());
        store.insertAccount(account);
        return account;
    }

    @Transactional(readOnly = true)
    public List<AccountRow> list(UUID ownerUserId, AssetAccountStatus status) {
        return store.listAccounts(ownerUserId, status);
    }

    @Transactional(readOnly = true)
    public AccountDetail detail(UUID ownerUserId, UUID accountId) {
        AccountRow account = store.findAccount(accountId, ownerUserId).orElseThrow(AssetAccountService::notFound);
        List<HoldingRow> holdings = store.holdings(ownerUserId, accountId);
        LocalDate last = holdings.stream()
                .map(HoldingRow::lastEntryDate)
                .filter(Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
        return new AccountDetail(account, holdings, last);
    }

    /**
     * 일부 필드 변경(JSON Merge Patch). {@code status}로 보관·보관 해제를 한다.
     * 보관하면 입력이 막히고 원장·보유는 그대로 남는다. 보관 해제는 활성 계좌 한도 안에서만 된다.
     */
    @Transactional
    public AccountRow update(UUID ownerUserId, UUID accountId, int expectedVersion, Map<String, Object> changes) {
        for (String key : changes.keySet()) {
            if (!PATCHABLE.contains(key)) {
                throw invalid(key, "바꿀 수 없는 항목입니다.");
            }
        }
        store.lockOwner(ownerUserId);
        AccountRow current = store.lockAccount(accountId, ownerUserId).orElseThrow(AssetAccountService::notFound);
        if (current.version() != expectedVersion) {
            throw versionConflict();
        }

        AssetAccountStatus status = current.status();
        if (changes.containsKey("status")) {
            status = parseStatus(changes.get("status"));
            if (status == AssetAccountStatus.ACTIVE && current.status() == AssetAccountStatus.ARCHIVED) {
                requireRoomForActiveAccount(ownerUserId);
            }
        }
        AccountRow updated = new AccountRow(
                current.id(),
                current.ownerUserId(),
                changes.containsKey("name") ? name(text(changes.get("name"), "name")) : current.name(),
                changes.containsKey("institutionLabel")
                        ? optional(text(changes.get("institutionLabel"), "institutionLabel"), 60, "institutionLabel",
                                "기관명은 60자까지 입력할 수 있습니다.")
                        : current.institutionLabel(),
                changes.containsKey("memo")
                        ? optional(text(changes.get("memo"), "memo"), 200, "memo", "메모는 200자까지 입력할 수 있습니다.")
                        : current.memo(),
                changes.containsKey("tradeAffectsCashDefault")
                        ? bool(changes.get("tradeAffectsCashDefault"), "tradeAffectsCashDefault")
                        : current.tradeAffectsCashDefault(),
                status,
                current.kind(),
                current.ledgerGeneration(),
                current.version() + 1,
                current.createdAt());
        if (!store.updateAccount(updated, expectedVersion, clock.instant())) {
            throw versionConflict();
        }
        if (status == AssetAccountStatus.ARCHIVED && current.status() == AssetAccountStatus.ACTIVE) {
            // 보관하면 그 계좌 자산의 배정을 끝낸다. 보관을 풀어도 배정은 자동으로 돌아오지 않는다 (SPEC 6장).
            lockPortfoliosHolding(accountId);
            for (UUID portfolioId : portfolios.endAllocationsOfAccount(accountId, clock.instant())) {
                portfolios.bumpStateGeneration(portfolioId);
                recalculations.forPortfolio(portfolioId, ownerUserId);
            }
        }
        if (status != current.status()) {
            // 계좌 보관·해제는 보유 범위를 바꾼다. 라벨을 다시 계산한다(그때까지 이전 라벨은 응답에서 빠진다).
            badges.requestRebuild(ownerUserId);
        }
        return updated;
    }

    /** 계좌와 그 거래 이력을 지운다. 호출 전에 재인증을 확인한다(컨트롤러). */
    @Transactional
    public void delete(UUID ownerUserId, UUID accountId, int expectedVersion) {
        store.lockOwner(ownerUserId);
        AccountRow current = store.lockAccount(accountId, ownerUserId).orElseThrow(AssetAccountService::notFound);
        if (current.version() != expectedVersion) {
            throw versionConflict();
        }
        // 그 계좌의 자산이 들어간 과거 평가는 금액·비중·이탈만 비운다(INV-05의 유일한 예외).
        // 평가 시각·계획 버전은 남고, 다른 스냅샷은 건드리지 않는다.
        java.util.Set<UUID> affected = lockPortfoliosHolding(accountId);
        snapshots.redactSnapshotsOfAccount(accountId, "ACCOUNT_DELETED", clock.instant());
        portfolios.deleteAllocationsOfAccount(accountId);
        store.deleteAccountWithLedger(accountId);
        for (UUID portfolioId : affected) {
            portfolios.bumpStateGeneration(portfolioId);
            recalculations.forPortfolio(portfolioId, ownerUserId);
        }
        badges.requestRebuild(ownerUserId);
    }

    /** 계좌 다음에 포트폴리오를 ID 순서로 잠근다(배정과 같은 순서). */
    private java.util.Set<UUID> lockPortfoliosHolding(UUID accountId) {
        java.util.Set<UUID> affected = new java.util.TreeSet<>(portfolios.portfoliosHoldingSlots(
                store.slotsOfAccount(accountId).stream().map(LedgerStore.SlotRef::assetSlotId).toList()));
        affected.forEach(portfolios::lockPortfolioById);
        return affected;
    }

    private void requireRoomForActiveAccount(UUID ownerUserId) {
        if (store.countActiveAccounts(ownerUserId) >= MAX_ACTIVE_ACCOUNTS) {
            throw new DomainException(
                    ErrorCode.ACCOUNT_LIMIT_EXCEEDED,
                    "활성 계좌는 " + MAX_ACTIVE_ACCOUNTS + "개까지 만들 수 있습니다. 쓰지 않는 계좌를 보관한 뒤 다시 시도해 주세요.");
        }
    }

    private static String name(String raw) {
        String value = raw == null ? "" : raw.strip();
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > 40) {
            throw invalid("name", "계좌 이름은 1~40자로 입력해 주세요.");
        }
        return value;
    }

    private static String optional(String raw, int max, String field, String message) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip();
        if (value.isEmpty()) {
            return null;
        }
        if (value.codePointCount(0, value.length()) > max) {
            throw invalid(field, message);
        }
        return value;
    }

    private static String text(Object value, String field) {
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw invalid(field, "글자로 입력해 주세요.");
    }

    private static boolean bool(Object value, String field) {
        if (value instanceof Boolean b) {
            return b;
        }
        throw invalid(field, "true 또는 false여야 합니다.");
    }

    private static AssetAccountStatus parseStatus(Object value) {
        if (value instanceof String text) {
            for (AssetAccountStatus status : AssetAccountStatus.values()) {
                if (status.name().equals(text)) {
                    return status;
                }
            }
        }
        throw invalid("status", "상태는 ACTIVE 또는 ARCHIVED여야 합니다.");
    }

    private static DomainException invalid(String field, String message) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    private static DomainException versionConflict() {
        return new DomainException(
                ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
    }

    static DomainException notFound() {
        return new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
    }
}
