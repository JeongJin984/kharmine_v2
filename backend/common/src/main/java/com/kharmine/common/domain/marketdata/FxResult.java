package com.kharmine.common.domain.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;

public record FxResult(List<Item> items, List<Missing> missing) {

    public FxResult {
        items = List.copyOf(items);
        missing = List.copyOf(missing);
    }

    /** rate = quote 통화 1단위의 KRW 값. */
    public record Item(Currency quoteCurrency, BigDecimal rate, Instant asOf) {
    }

    public record Missing(Currency quoteCurrency, String reason) {
    }
}
