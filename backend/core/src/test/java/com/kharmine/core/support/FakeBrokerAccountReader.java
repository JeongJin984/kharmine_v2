package com.kharmine.core.support;

import com.kharmine.common.application.accountimport.BrokerAccountReader;
import com.kharmine.common.domain.marketdata.MarketDataException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** 테스트용 증권사. 네트워크를 쓰지 않는다. */
public final class FakeBrokerAccountReader implements BrokerAccountReader {

    public volatile Balance balance = new Balance(List.of(), List.of(), true);
    public volatile MarketDataException failure;
    public final AtomicInteger calls = new AtomicInteger();

    @Override
    public Balance read(Credentials credentials) {
        calls.incrementAndGet();
        if (failure != null) {
            throw failure;
        }
        return balance;
    }
}
