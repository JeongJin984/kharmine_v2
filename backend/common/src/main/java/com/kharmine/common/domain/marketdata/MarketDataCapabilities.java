package com.kharmine.common.domain.marketdata;

import java.util.Set;

/** 모르는 항목은 false/빈 값으로 둔다 (ARCH 11장). */
public record MarketDataCapabilities(
        String providerCode,
        MarketDataMode mode,
        Set<String> supportedMarkets,
        boolean supportsFx,
        Set<PriceType> supportedPriceTypes,
        RateLimitPolicy rateLimitPolicy) {

    public MarketDataCapabilities {
        supportedMarkets = Set.copyOf(supportedMarkets);
        supportedPriceTypes = Set.copyOf(supportedPriceTypes);
    }

    public record RateLimitPolicy(int requestsPerSecond) {
    }
}
