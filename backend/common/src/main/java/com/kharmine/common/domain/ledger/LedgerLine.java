package com.kharmine.common.domain.ledger;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * 거래 리비전 한 건의 내용 (DB 5장 ledger_entry_revision).
 *
 * <p>ADJUSTMENT는 {@code adjustmentTarget}(맞출 값)과 함께, 저장 시점에 계산한 차이를
 * {@code quantity}(종목) 또는 {@code cashAmount}(현금)에 부호 있는 값으로 담는다.
 */
public record LedgerLine(
        EntryType type,
        LocalDate tradeDate,
        UUID instrumentId,
        String currency,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal feeAmount,
        BigDecimal taxAmount,
        BigDecimal cashAmount,
        boolean affectsCash,
        BigDecimal adjustmentTarget,
        String note) {

    public LedgerLine withAdjustmentDelta(BigDecimal delta) {
        return instrumentId != null
                ? new LedgerLine(type, tradeDate, instrumentId, currency, delta, unitPrice, feeAmount, taxAmount,
                        null, affectsCash, adjustmentTarget, note)
                : new LedgerLine(type, tradeDate, null, currency, null, unitPrice, feeAmount, taxAmount,
                        delta, affectsCash, adjustmentTarget, note);
    }
}
