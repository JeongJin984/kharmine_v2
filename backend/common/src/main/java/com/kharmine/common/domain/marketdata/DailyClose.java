package com.kharmine.common.domain.marketdata;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Currency;

/**
 * 한 종목의 하루 시세. {@code tradeDate}는 그 시장의 거래일이다 (ARCH 11장, ADR 0041).
 * 시가·고가·저가는 제공자가 주지 않으면 null이다.
 */
public record DailyClose(
        LocalDate tradeDate, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, Currency currency) {

    public static DailyClose closeOnly(LocalDate tradeDate, BigDecimal close, Currency currency) {
        return new DailyClose(tradeDate, null, null, null, close, currency);
    }
}
