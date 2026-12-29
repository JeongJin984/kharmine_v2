package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.portfolio.PortfolioStore.SlotRow;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.ledger.AssetAccountKind;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 한 포트폴리오에는 실물 계좌나 가상 계좌 중 한쪽 자산만 담는다 (INV-22, ADR 0027). */
final class AccountKinds {

    private AccountKinds() {
    }

    /** 배정을 새로 넣기 전에 부른다. 포트폴리오 행은 이미 잠겨 있어야 한다. 비어 있으면 어느 쪽이든 담을 수 있다. */
    static void requireSame(PortfolioStore store, UUID portfolioId, SlotRow slot) {
        Set<AssetAccountKind> present = store.lockAccountKinds(portfolioId);
        if (present.isEmpty() || present.equals(Set.of(slot.accountKind()))) {
            return;
        }
        String message = present.size() > 1
                ? "실물 자산과 가상 자산이 이미 섞여 있는 포트폴리오입니다. 한쪽을 먼저 해제해 주세요."
                : slot.accountKind() == AssetAccountKind.VIRTUAL
                        ? "실물 포트폴리오에는 가상 계좌의 자산을 넣을 수 없습니다. 실물 계좌의 자산만 담을 수 있습니다."
                        : "가상 포트폴리오에는 실물 계좌의 자산을 넣을 수 없습니다. 가상 계좌의 자산만 담을 수 있습니다.";
        throw new DomainException(
                ErrorCode.ACCOUNT_KIND_MISMATCH, message,
                Map.of("assetSlotId", slot.id().toString(), "portfolioId", portfolioId.toString()));
    }
}
