package com.kharmine.core.api.accountimport;

import com.kharmine.common.application.accountimport.AccountImportService;
import com.kharmine.common.application.accountimport.BrokerAccountReader;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Broker;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.integrations.marketdata.ls.LsSecAccountReader;
import com.kharmine.common.integrations.marketdata.ls.LsSecMarketDataAdapter;
import java.time.Clock;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 계좌 불러오기는 core에서만, 설정으로 켰을 때만 동작한다 (ADR 0020). 운영은 승인 전까지 켤 수 없다. */
@Configuration(proxyBeanMethods = false)
class AccountImportConfiguration {

    @Bean
    @ConditionalOnProperty(name = "ACCOUNT_IMPORT_ENABLED", havingValue = "true")
    BrokerAccountReader lsSecAccountReader(Clock clock) {
        return new LsSecAccountReader(
                LsSecMarketDataAdapter.BASE_URL, clock, duration -> {
                    try {
                        Thread.sleep(duration.toMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
    }

    /** 꺼져 있으면 증권사가 없는 채로 만들어지고, 요청은 501로 답한다. */
    @Bean
    AccountImportService accountImportService(
            ObjectProvider<BrokerAccountReader> lsSec, LedgerStore store, AssetAccountService accounts,
            LedgerService ledger, PortfolioService portfolios, Clock clock) {
        BrokerAccountReader reader = lsSec.getIfAvailable();
        return new AccountImportService(
                reader == null ? Map.of() : Map.of(Broker.LS_SEC, reader), store, accounts, ledger, portfolios, clock);
    }
}
