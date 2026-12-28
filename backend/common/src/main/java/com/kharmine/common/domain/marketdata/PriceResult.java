package com.kharmine.common.domain.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;

public record PriceResult(List<Item> items, List<Missing> missing, List<String> providerWarnings) {

    /** 이 종목만 일시적으로 못 받았다. 정해진 횟수 안에서 다시 시도한다. */
    public static final String TEMPORARY_FAILURE = "TEMPORARY_FAILURE";

    public PriceResult {
        items = List.copyOf(items);
        missing = List.copyOf(missing);
        providerWarnings = List.copyOf(providerWarnings);
    }

    public record Item(UUID instrumentId, BigDecimal price, Currency currency, PriceType priceType, Instant asOf) {
    }

    public record Missing(UUID instrumentId, String reason) {
    }
}
