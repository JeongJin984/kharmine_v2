package com.kharmine.common.domain.marketdata;

import java.util.Currency;
import java.util.List;

public record InstrumentMasterPage(List<Item> items, String nextCursor) {

    public InstrumentMasterPage {
        items = List.copyOf(items);
    }

    /** {@code isin}은 없을 수 있다(null). */
    public record Item(
            String providerInstrumentId,
            String mic,
            String symbol,
            String name,
            Currency currency,
            String assetType,
            String isin) {
    }
}
