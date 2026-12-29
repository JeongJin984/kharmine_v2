package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 포트폴리오 삭제 (PF-01, ADR 0033). 딸린 기록을 모두 지우고 원장(계좌·거래·보유)은 건드리지 않는다(INV-04). */
@Service
public class PortfolioDeletionService {

    private final PortfolioStore store;
    private final ReportObjects objects;

    public PortfolioDeletionService(PortfolioStore store, ReportObjects objects) {
        this.store = store;
        this.objects = objects;
    }

    /**
     * 되돌릴 수 없다. 보관한 포트폴리오도 지울 수 있다. 본문 파일은 30일 뒤 정리 작업이 지운다.
     *
     * @param confirmName 사용자가 다시 적은 지금 이름. 앞뒤 공백만 무시한다
     */
    @Transactional
    public void delete(UUID ownerUserId, UUID portfolioId, int expectedVersion, String confirmName) {
        PortfolioRow portfolio =
                store.lockPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
        if (portfolio.version() != expectedVersion) {
            throw PortfolioService.versionConflict();
        }
        if (confirmName == null || !confirmName.strip().equals(portfolio.name())) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "포트폴리오 이름이 다릅니다.",
                    Map.of("confirmName", "지금 이름을 그대로 입력해 주세요."));
        }
        // 잠금 순서: 포트폴리오 → 리포트. 잠근 뒤에 읽어야 방금 발행된 본문도 빠지지 않는다.
        store.lockReportsOf(portfolioId);
        objects.scheduleDeletion(store.bodyObjectKeysOf(portfolioId));
        store.deletePortfolio(portfolioId);
    }
}
