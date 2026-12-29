package com.kharmine.mcp.scope;

import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.ledger.LedgerStore.EntryRow;
import com.kharmine.common.application.portfolio.PortfolioStore;
import com.kharmine.common.application.portfolio.PortfolioStore.AllocationRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.SlotRow;
import com.kharmine.common.application.report.ReportService;
import com.kharmine.common.application.report.ReportService.ReportMeta;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * AI가 다룰 수 있는 자원만 찾아 준다 (INV-23, ADR 0032). 도구는 자원을 여기서만 찾는다.
 *
 * <p>없는 것, 남의 것, 실물인 것은 모두 같은 {@link #notFound()}다. 실물 자산이 담긴 적이 한 번이라도 있는 포트폴리오는
 * 지금 비어 있어도 막는다. 자산을 담은 적이 없는 포트폴리오는 다룰 수 있다.
 */
@Component
public class VirtualScope {

    private final LedgerStore ledger;
    private final PortfolioStore portfolios;
    private final ReportService reports;
    private final TransactionTemplate writing;
    private final TransactionTemplate reading;

    public VirtualScope(
            LedgerStore ledger, PortfolioStore portfolios, ReportService reports, PlatformTransactionManager manager) {
        this.ledger = ledger;
        this.portfolios = portfolios;
        this.reports = reports;
        this.writing = new TransactionTemplate(manager);
        this.reading = new TransactionTemplate(manager);
        this.reading.setReadOnly(true);
    }

    // --- 찾기 ---

    public List<AccountRow> accounts(UUID owner, AssetAccountStatus status) {
        return ledger.listAccounts(owner, status).stream()
                .filter(account -> account.kind() == AssetAccountKind.VIRTUAL)
                .toList();
    }

    public AccountRow account(UUID owner, UUID accountId) {
        return ledger.findAccount(accountId, owner)
                .filter(account -> account.kind() == AssetAccountKind.VIRTUAL)
                .orElseThrow(VirtualScope::notFound);
    }

    public EntryRow entry(UUID owner, UUID entryId) {
        EntryRow entry = ledger.findEntry(entryId, owner).orElseThrow(VirtualScope::notFound);
        account(owner, entry.accountId());
        return entry;
    }

    public SlotRow slot(UUID owner, UUID assetSlotId) {
        return portfolios.findSlot(assetSlotId, owner)
                .filter(slot -> slot.accountKind() == AssetAccountKind.VIRTUAL)
                .orElseThrow(VirtualScope::notFound);
    }

    /** AI에게 보여 줄 수 있는 포트폴리오. */
    public List<PortfolioRow> portfolios(UUID owner) {
        return portfolios.listPortfolios(owner).stream()
                .filter(portfolio -> !portfolio.heldRealAssets())
                .toList();
    }

    public PortfolioRow portfolio(UUID owner, UUID portfolioId) {
        return portfolios.findPortfolio(portfolioId, owner)
                .filter(portfolio -> !portfolio.heldRealAssets())
                .orElseThrow(VirtualScope::notFound);
    }

    public AllocationRow allocation(UUID owner, UUID allocationId) {
        AllocationRow allocation = portfolios.findAllocation(allocationId, owner).orElseThrow(VirtualScope::notFound);
        portfolio(owner, allocation.portfolioId());
        return allocation;
    }

    public ReportMeta report(UUID owner, UUID reportId) {
        ReportMeta meta;
        try {
            meta = reports.meta(owner, reportId);
        } catch (DomainException e) {
            if (e.code() == ErrorCode.RESOURCE_NOT_FOUND) {
                throw notFound();
            }
            throw e;
        }
        portfolio(owner, meta.report().portfolioId());
        return meta;
    }

    // --- 실행 ---

    /** 확인과 읽기를 같은 스냅샷에서 한다. 확인한 뒤 실물 자산이 담겨도 그 값은 보이지 않는다. */
    public <T> T read(Supplier<T> action) {
        return reading.execute(status -> action.get());
    }

    /**
     * 바꿀 계좌와 포트폴리오를 잠그고 다시 확인한 뒤 {@code action}을 같은 트랜잭션에서 실행한다.
     *
     * <p>잠금 순서는 다른 유스케이스와 같다: 사용자 → 계좌(ID 순) → 포트폴리오(ID 순). 계좌의 구분은 바뀌지 않는다.
     * 포트폴리오에 자산을 담는 쪽도 포트폴리오를 먼저 잠그므로, 확인한 뒤에 실물 자산이 담길 수 없다. 잠금보다 먼저
     * 일반 조회를 하면 안 된다(그 시점의 스냅샷으로 확인하게 된다).
     */
    public <T> T write(UUID owner, Collection<UUID> accountIds, Collection<UUID> portfolioIds, Supplier<T> action) {
        return writing.execute(status -> {
            ledger.lockOwner(owner);
            for (UUID accountId : new TreeSet<>(accountIds)) {
                ledger.lockAccount(accountId, owner)
                        .filter(account -> account.kind() == AssetAccountKind.VIRTUAL)
                        .orElseThrow(VirtualScope::notFound);
            }
            for (UUID portfolioId : new TreeSet<>(portfolioIds)) {
                portfolios.lockPortfolio(portfolioId, owner)
                        .filter(portfolio -> !portfolio.heldRealAssets())
                        .orElseThrow(VirtualScope::notFound);
            }
            for (UUID accountId : accountIds) {
                if (portfolios.accountSharedRealPortfolio(accountId)) {
                    // 예전에 실물과 섞인 포트폴리오에 담긴 계좌. 바꾸면 그 포트폴리오의 평가가 바뀐다.
                    throw new DomainException(
                            ErrorCode.INVALID_REQUEST, "이 계좌는 AI로 바꿀 수 없습니다. 사용자가 화면에서 직접 바꿔야 합니다.");
                }
            }
            return action.get();
        });
    }

    /** 막힌 것과 없는 것을 구별할 수 없게 언제나 같은 문장이다. */
    public static DomainException notFound() {
        return new DomainException(
                ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다. AI는 가상 계좌와 가상 포트폴리오만 다룰 수 있습니다.");
    }
}
