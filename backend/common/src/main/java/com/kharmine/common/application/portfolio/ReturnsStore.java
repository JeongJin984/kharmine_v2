package com.kharmine.common.application.portfolio;

import com.kharmine.common.domain.ledger.EntryType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** 수익률 그래프가 읽는 배정 이력과 거래 (SPEC 9장, ADR 0041). 읽기만 한다. */
public interface ReturnsStore {

    /**
     * 배정 한 구간.
     *
     * @param quantity 일부 배정한 수량. 전량 배정이면 null
     * @param validTo 아직 유효하면 null
     */
    record AllocationSpan(
            UUID assetSlotId, boolean cash, UUID instrumentId, String venueMic, String currency, String symbol,
            String name,
            BigDecimal quantity, Instant validFrom, Instant validTo) {
    }

    /** 지금 리비전의 거래 한 줄(지운 거래 제외). 종목 자산은 그 종목의 거래, 현금 자산은 그 통화의 입금·출금만. */
    record TradeLine(
            UUID assetSlotId, EntryType type, LocalDate tradeDate, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal cashAmount, Instant createdAt) {
    }

    /** 끝난 것까지 포함한 이 포트폴리오의 배정 전부. */
    List<AllocationSpan> allocations(UUID portfolioId);

    /** 거래일, 입력 순. */
    List<TradeLine> lines(Collection<UUID> assetSlotIds);
}
