package com.kharmine.core.seed;

import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.application.ledger.LedgerStore.InstrumentRow;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.MarketDataStore.ProviderRef;
import com.kharmine.common.domain.identity.EmailAddress;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.domain.marketdata.InstrumentMasterPage;
import com.kharmine.common.domain.marketdata.MarketDataMode;
import com.kharmine.common.integrations.marketdata.mock.MockMarketDataAdapter;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 데모 사용자 A의 계좌·거래 (TEST 3장 fixture). 가상 종목 X·Y·Z와 USD 종목을 카탈로그에 넣고,
 * 계좌1·계좌2에 fixture 거래를 원장 유스케이스로 입력한다(보유는 원장에서 계산된다).
 *
 * <p>사용자 A에게 계좌가 하나라도 있으면 아무것도 하지 않는다. 활성 제공자가 MOCK일 때만 동작한다.
 * 종목 목록은 모의 fixture에서 읽는다(외부 호출이 아니다). 가격은 넣지 않는다. 가격은 worker가 받는다.
 */
@Component
@Profile(SeedConfiguration.PROFILE)
@Order(30)
class DemoLedgerSeeder implements DevSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoLedgerSeeder.class);
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    private final UserAccountStore users;
    private final AssetAccountService accounts;
    private final LedgerService ledger;
    private final MarketDataStore marketData;
    private final Clock clock;
    private final String configuredProvider;

    DemoLedgerSeeder(
            UserAccountStore users, AssetAccountService accounts, LedgerService ledger, MarketDataStore marketData,
            Clock clock, @Value("${MARKET_DATA_PROVIDER:MOCK}") String configuredProvider) {
        this.users = users;
        this.accounts = accounts;
        this.ledger = ledger;
        this.marketData = marketData;
        this.clock = clock;
        this.configuredProvider = configuredProvider;
    }

    @Override
    public String name() {
        return "demo instruments and user A ledger";
    }

    @Override
    public void seed() {
        ProviderRef provider = marketData.activeProvider();
        // 처음 띄울 때는 worker가 아직 제공자를 바꾸지 않았으므로 설정도 함께 본다.
        if (provider.mode() != MarketDataMode.MOCK || !"MOCK".equals(configuredProvider)) {
            log.info("Active provider is not MOCK. Demo ledger was not created.");
            return;
        }
        LocalDate today = LocalDate.now(clock.withZone(SERVICE_ZONE));
        MockMarketDataAdapter fixture = new MockMarketDataAdapter();
        for (String market : List.of("XKRX", "XNAS")) {
            String cursor = null;
            do {
                InstrumentMasterPage page = fixture.listInstruments(market, cursor);
                page.items().forEach(item -> marketData.upsertInstrument(item, provider, clock.instant(), today));
                cursor = page.nextCursor();
            } while (cursor != null);
        }

        UUID userA = users.findByEmailNormalized(EmailAddress.parse(DemoUsersSeeder.USER_A_EMAIL).normalized())
                .map(account -> account.id())
                .orElse(null);
        if (userA == null) {
            log.info("Demo user A does not exist. Demo ledger was not created.");
            return;
        }
        if (!accounts.list(userA, null).isEmpty()) {
            log.info("Demo user A already has accounts. Demo ledger left unchanged.");
            return;
        }
        // 미래 날짜가 되지 않도록 어제 날짜로 넣는다.
        LocalDate tradeDate = today.minusDays(1);
        UUID account1 = accounts.create(userA, "계좌1", "데모 증권", "데모 데이터", true).id();
        UUID account2 = accounts.create(userA, "계좌2", "데모 증권", "데모 데이터", true).id();
        cashIn(userA, account1, tradeDate, "6500000");
        buy(userA, account1, tradeDate, "KHX", "90", "50000");
        buy(userA, account1, tradeDate, "KHZ", "20", "100000");
        cashIn(userA, account2, tradeDate, "3500000");
        buy(userA, account2, tradeDate, "KHY", "50", "50000");
        log.info("Demo ledger created for user A. accounts=2 transactions=5");
    }

    private void cashIn(UUID user, UUID account, LocalDate date, String amount) {
        ledger.record(user, new TransactionInput(
                account,
                new LedgerLine(EntryType.CASH_IN, date, null, "KRW", null, null, null, null, new BigDecimal(amount),
                        false, null, null),
                null));
    }

    private void buy(UUID user, UUID account, LocalDate date, String symbol, String quantity, String price) {
        InstrumentRow instrument = ledger.searchInstruments("XKRX", symbol, 5).stream()
                .filter(row -> row.symbol().equals(symbol))
                .findFirst()
                .orElseThrow();
        ledger.record(user, new TransactionInput(
                account,
                new LedgerLine(EntryType.BUY, date, instrument.id(), "KRW", new BigDecimal(quantity),
                        new BigDecimal(price), null, null, null, true, null, null),
                true));
    }
}
