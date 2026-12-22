package com.kharmine.core.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.id.UuidV7;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * TEST 3장 fixture: 가상 종목 X·Y·Z(KRW)와 USD 종목, 사용자 A의 계좌 두 개와 거래.
 * 종목은 고정 ID로 한 번만 넣고(여러 테스트가 함께 쓴다), 계좌·거래는 테스트마다 새 사용자로 만든다.
 */
public final class LedgerFixture {

    public static final UUID X = UUID.fromString("018f0000-0000-7000-8000-00000000a001");
    public static final UUID Y = UUID.fromString("018f0000-0000-7000-8000-00000000a002");
    public static final UUID Z = UUID.fromString("018f0000-0000-7000-8000-00000000a003");
    /** USD 상장, 소수 수량 허용. */
    public static final UUID US = UUID.fromString("018f0000-0000-7000-8000-00000000a004");

    public static final String TRADE_DATE = "2026-12-01";

    private LedgerFixture() {
    }

    public static void ensureInstruments(JdbcClient jdbc) {
        insert(jdbc, X, "XKRX", "KHX", "KRW", "가상종목 X", false);
        insert(jdbc, Y, "XKRX", "KHY", "KRW", "가상종목 Y", false);
        insert(jdbc, Z, "XKRX", "KHZ", "KRW", "가상종목 Z", false);
        insert(jdbc, US, "XNAS", "KHUS", "USD", "Virtual US ETF", true);
    }

    private static void insert(
            JdbcClient jdbc, UUID id, String mic, String symbol, String currency, String name, boolean fractional) {
        jdbc.sql("""
                        INSERT IGNORE INTO instrument (id, created_at, updated_at, venue_mic, symbol, currency,
                            asset_type, name, fractional_allowed, valid_from)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), ?, ?, ?, ?, ?, ?, '2020-01-01')
                        """)
                .params(UuidV7.toBytes(id), mic, symbol, currency, fractional ? "ETF" : "STOCK", name, fractional)
                .update();
        // 모의 제공자의 종목 코드와 연결한다(종목 마스터 동기화가 하는 일).
        jdbc.sql("""
                        INSERT IGNORE INTO provider_instrument_map (provider_id, provider_instrument_id, instrument_id,
                            valid_from, valid_to)
                        SELECT p.id, ?, ?, '2020-01-01', NULL FROM market_data_provider p WHERE p.code = 'MOCK'
                        """)
                .params("MOCK:" + mic + ":" + symbol, UuidV7.toBytes(id))
                .update();
    }

    public static String createAccount(ApiClient client, String name) {
        ApiClient.Response response = client.send(
                "POST", "/accounts", Map.of("name", name), Map.of("Idempotency-Key", key()));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.data().path("id").asString();
    }

    public static ApiClient.Response record(ApiClient client, Map<String, Object> body) {
        return client.send("POST", "/transactions", body, Map.of("Idempotency-Key", key()));
    }

    public static ApiClient.Response recordOk(ApiClient client, Map<String, Object> body) {
        ApiClient.Response response = record(client, body);
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response;
    }

    public static Map<String, Object> cashIn(String accountId, String amount) {
        return entry(accountId, "CASH_IN", Map.of("currency", "KRW", "cashAmount", amount));
    }

    public static Map<String, Object> buy(String accountId, UUID instrument, String quantity, String price) {
        return entry(accountId, "BUY", Map.of(
                "instrumentId", instrument.toString(), "currency", instrument.equals(US) ? "USD" : "KRW",
                "quantity", quantity, "unitPrice", price));
    }

    public static Map<String, Object> sell(String accountId, UUID instrument, String quantity, String price) {
        return entry(accountId, "SELL", Map.of(
                "instrumentId", instrument.toString(), "currency", instrument.equals(US) ? "USD" : "KRW",
                "quantity", quantity, "unitPrice", price));
    }

    public static Map<String, Object> entry(String accountId, String type, Map<String, Object> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("accountId", accountId);
        body.put("entryType", type);
        body.put("tradeDate", TRADE_DATE);
        body.putAll(fields);
        return body;
    }

    /**
     * 사용자 A의 fixture 거래(수수료·세금 0, 현금 반영 켜짐).
     * 계좌1: CASH_IN 6,500,000 → BUY X 90×50,000 → BUY Z 20×100,000 → 현금 0.
     * 계좌2: CASH_IN 3,500,000 → BUY Y 50×50,000 → 현금 1,000,000.
     *
     * @return {계좌1 ID, 계좌2 ID}
     */
    public static String[] userALedger(ApiClient client) {
        String account1 = createAccount(client, "계좌1");
        String account2 = createAccount(client, "계좌2");
        recordOk(client, cashIn(account1, "6500000"));
        recordOk(client, buy(account1, X, "90", "50000"));
        recordOk(client, buy(account1, Z, "20", "100000"));
        recordOk(client, cashIn(account2, "3500000"));
        recordOk(client, buy(account2, Y, "50", "50000"));
        return new String[] {account1, account2};
    }

    public static String key() {
        return "test-" + UUID.randomUUID();
    }
}
