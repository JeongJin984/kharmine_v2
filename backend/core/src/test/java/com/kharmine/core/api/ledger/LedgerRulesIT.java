package com.kharmine.core.api.ledger;

import static com.kharmine.core.support.LedgerFixture.US;
import static com.kharmine.core.support.LedgerFixture.X;
import static com.kharmine.core.support.LedgerFixture.buy;
import static com.kharmine.core.support.LedgerFixture.cashIn;
import static com.kharmine.core.support.LedgerFixture.createAccount;
import static com.kharmine.core.support.LedgerFixture.entry;
import static com.kharmine.core.support.LedgerFixture.key;
import static com.kharmine.core.support.LedgerFixture.record;
import static com.kharmine.core.support.LedgerFixture.recordOk;
import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** 인수 테스트 밖의 계좌·원장 규칙 (SPEC 6장, REST_API 1.7·2.2, TEST 3장 독립 시나리오). */
class LedgerRulesIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    javax.sql.DataSource dataSource;

    @BeforeEach
    void instruments() {
        LedgerFixture.ensureInstruments(jdbc);
    }

    private static String quantityOf(ApiClient client, String accountId, String kindOrInstrument) {
        for (JsonNode holding : client.get("/accounts/" + accountId).data().path("holdings")) {
            if (kindOrInstrument.equals(holding.path("currency").asString())
                            && holding.path("kind").asString().equals("CASH")
                    || kindOrInstrument.equals(holding.path("instrumentId").asString(""))) {
                return holding.path("quantity").asString();
            }
        }
        return null;
    }

    @Test
    void at93_storedAverageCostsAreRecalculatedAsTheMovingAverage() {
        ApiClient alice = loggedIn(verifiedUser());
        java.util.Random random = new java.util.Random(20261228);
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        for (int round = 0; round < 4; round++) {
            String account = createAccount(alice, "이동평균 " + round);
            int held = 0;
            for (int i = 0; i < 14; i++) {
                // 넷에 하나는 전부 팔고, 하나는 절반을 판다. 첫 계좌는 단가 없는 보유로 시작한다.
                int pick = random.nextInt(4);
                boolean sells = held > 1 && pick < 2;
                int quantity = sells ? (pick == 0 ? held : held / 2) : 1 + random.nextInt(50);
                Map<String, Object> body = new java.util.LinkedHashMap<>(entry(
                        account, sells ? "SELL" : i == 0 ? "OPENING_POSITION" : "BUY", Map.of(
                                "instrumentId", X.toString(), "currency", "KRW", "quantity", "" + quantity,
                                "affectsCash", false)));
                if (i > 0 || round > 0) {
                    body.put("unitPrice", (1 + random.nextInt(90_000)) + "." + random.nextInt(100));
                }
                body.put("tradeDate", "2026-01-" + (10 + i / 2));
                recordOk(alice, body);
                held += sells ? -quantity : quantity;
            }
            expected.put(account, averageCostOf(alice, account));
        }
        assertThat(expected.values()).anyMatch(java.util.Objects::nonNull);

        // 예전 방식으로 저장된 값을 흉내 낸 뒤, 마이그레이션의 SQL이 Java와 같은 값을 내는지 본다.
        jdbc.sql("""
                        UPDATE holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id
                            JOIN asset_account a ON a.id = s.account_id
                        SET h.average_cost = 1 WHERE a.name LIKE '이동평균 %'
                        """).update();
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                        false, false, "UTF-8",
                        new org.springframework.core.io.ClassPathResource("db/migration/V0083__moving_average_cost.sql"))
                .execute(dataSource);
        expected.forEach((account, cost) -> {
            String actual = averageCostOf(alice, account);
            if (cost == null) {
                assertThat(actual).isNull();
            } else {
                assertThat(new java.math.BigDecimal(actual)).isCloseTo(
                        new java.math.BigDecimal(cost), org.assertj.core.data.Offset.offset(
                                new java.math.BigDecimal("0.00001")));
            }
        });
    }

    private static String averageCostOf(ApiClient client, String accountId) {
        JsonNode cost = client.get("/accounts/" + accountId).data().path("holdings").get(0).path("averageCost");
        return cost.isNull() ? null : cost.asString();
    }

    @Test
    void openingPositionAloneRegistersAHoldingWithoutCash() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "기초 보유");

        recordOk(alice, entry(account, "OPENING_POSITION", Map.of(
                "instrumentId", X.toString(), "currency", "KRW", "quantity", "90", "unitPrice", "48000")));

        JsonNode holdings = alice.get("/accounts/" + account).data().path("holdings");
        assertThat(holdings).hasSize(1);
        assertThat(holdings.get(0).path("quantity").asString()).isEqualTo("90.0000000000");
        assertThat(holdings.get(0).path("averageCost").asString()).isEqualTo("48000.0000000000");
        assertThat(alice.get("/accounts/" + account).data().path("lastEntryDate").asString())
                .isEqualTo(LedgerFixture.TRADE_DATE);
    }

    @Test
    void buyWithoutCashEffectLeavesCashUnchangedAndDefaultComesFromTheAccount() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "현금 미반영");
        recordOk(alice, cashIn(account, "1000"));

        Map<String, Object> noCash = new LinkedHashMap<>(buy(account, X, "1", "400"));
        noCash.put("affectsCash", false);
        recordOk(alice, noCash);
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("1000.0000000000");

        // 지정하지 않으면 계좌 기본값(켜짐)을 따른다.
        recordOk(alice, buy(account, X, "1", "400"));
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("600.0000000000");

        // 계좌 기본값을 끄면 이후 거래는 현금에 반영되지 않는다.
        String etag = alice.get("/accounts/" + account).headers().firstValue("ETag").orElseThrow();
        assertThat(alice.send("PATCH", "/accounts/" + account, Map.of("tradeAffectsCashDefault", false),
                                Map.of("If-Match", etag))
                        .status())
                .isEqualTo(200);
        recordOk(alice, buy(account, X, "1", "400"));
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("600.0000000000");
        assertThat(quantityOf(alice, account, X.toString())).isEqualTo("3.0000000000");
    }

    @Test
    @DisplayName("AT-85 현금을 0 아래로 줄이는 입력·정정·삭제는 422이고 아무것도 남지 않는다")
    void at85_negativeCashIsRejected() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "마이너스 현금");
        ApiClient.Response deposit = recordOk(alice, cashIn(account, "1500"));

        ApiClient.Response refused = record(alice, buy(account, X, "2", "1000"));
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.errorCode()).isEqualTo("NEGATIVE_CASH");
        assertThat(refused.body().path("error").path("details").path("shortfall").asString())
                .isEqualTo("500.0000000000");
        assertThat(refused.body().path("error").path("details").path("currency").asString()).isEqualTo("KRW");
        assertThat(record(alice, entry(account, "CASH_OUT", Map.of("currency", "KRW", "cashAmount", "1501")))
                .errorCode()).isEqualTo("NEGATIVE_CASH");
        // 통화는 따로 본다. 원화가 있어도 달러로는 못 산다.
        assertThat(record(alice, buy(account, US, "1", "1")).errorCode()).isEqualTo("NEGATIVE_CASH");
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(1);

        ApiClient.Response preview =
                alice.send("POST", "/transactions/previews", buy(account, X, "2", "1000"), Map.of());
        assertThat(preview.data().path("tradeAmount").asString()).isEqualTo("2000.0000000000");
        assertThat(preview.data().path("cashShortfall").asString()).isEqualTo("500.0000000000");

        // 딱 0원이 되는 매수는 된다. 그 뒤에 이미 쓴 입금은 지우거나 줄일 수 없다.
        recordOk(alice, buy(account, X, "1", "1500"));
        String entryId = deposit.data().path("transaction").path("entryId").asString();
        assertThat(alice.send("DELETE", "/transactions/" + entryId, null, Map.of("If-Match", deposit.etag()))
                .errorCode()).isEqualTo("NEGATIVE_CASH");
        assertThat(alice.send("PATCH", "/transactions/" + entryId, cashIn(account, "1499"),
                Map.of("If-Match", deposit.etag())).errorCode()).isEqualTo("NEGATIVE_CASH");
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("0.0000000000");
    }

    @Test
    @DisplayName("AT-85 모자란 만큼 입금을 함께 기록하는 매수: 둘 다 저장되고 현금은 0")
    void at85_shortfallCanBeDepositedTogether() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "부족분 입금");
        recordOk(alice, cashIn(account, "300"));
        Map<String, Object> purchase = new LinkedHashMap<>(buy(account, X, "2", "1000"));
        purchase.put("feeAmount", "10");
        purchase.put("depositShortfall", true);
        recordOk(alice, purchase);

        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("0.0000000000");
        var items = alice.get("/transactions?accountId=" + account).data().path("items");
        assertThat(items).hasSize(3);
        assertThat(items.toString()).contains("\"cashAmount\":\"1710.0000000000\"");

        // 현금이 충분하면 입금을 만들지 않는다.
        recordOk(alice, cashIn(account, "5000"));
        recordOk(alice, purchase);
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(5);
    }

    @Test
    @DisplayName("AT-85 예전에 저장된 음수 현금은 늘릴 수 있고, 더 줄일 수는 없다")
    void at85_existingNegativeCashCanBeRepaired() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "예전 기록");
        ApiClient.Response in = recordOk(alice, cashIn(account, "1000"));
        recordOk(alice, buy(account, X, "1", "1000"));
        // 막기 전의 기록을 흉내 낸다: 원장의 입금액과 보유를 직접 줄인다.
        byte[] entryId = UuidV7.toBytes(UUID.fromString(
                in.data().path("transaction").path("entryId").asString()));
        jdbc.sql("UPDATE ledger_entry_revision SET cash_amount = 400 WHERE entry_id = ?").param(entryId).update();
        jdbc.sql("UPDATE holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id SET h.quantity = -600 "
                        + "WHERE s.kind = 'CASH' AND s.account_id = ?")
                .param(UuidV7.toBytes(UUID.fromString(account))).update();

        assertThat(record(alice, entry(account, "FEE", Map.of("currency", "KRW", "cashAmount", "1"))).errorCode())
                .isEqualTo("NEGATIVE_CASH");
        recordOk(alice, cashIn(account, "100"));
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("-500.0000000000");
    }

    @Test
    void feesAndTaxesAreIncludedInTheCashEffectAndPreviewDoesNotSave() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "수수료");
        recordOk(alice, cashIn(account, "100000"));
        Map<String, Object> purchase = new LinkedHashMap<>(buy(account, X, "10", "1000"));
        purchase.put("feeAmount", "15");
        purchase.put("taxAmount", "5");

        ApiClient.Response preview = alice.send("POST", "/transactions/previews", purchase, Map.of());
        assertThat(preview.status()).isEqualTo(200);
        assertThat(preview.data().path("resultingQuantity").asString()).isEqualTo("10.0000000000");
        assertThat(preview.data().path("resultingCash").asString()).isEqualTo("89980.0000000000");
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(1);
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("100000.0000000000");

        recordOk(alice, purchase);
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("89980.0000000000");
        Map<String, Object> sale = new LinkedHashMap<>(LedgerFixture.sell(account, X, "4", "1500"));
        sale.put("feeAmount", "10");
        sale.put("taxAmount", "20");
        recordOk(alice, sale);
        // 89,980 + 4×1,500 − 10 − 20
        assertThat(quantityOf(alice, account, "KRW")).isEqualTo("95950.0000000000");
        // 미리보기도 음수 보유는 거부한다.
        assertThat(alice.send("POST", "/transactions/previews", LedgerFixture.sell(account, X, "7", "1"), Map.of())
                        .errorCode())
                .isEqualTo("NEGATIVE_HOLDING");
    }

    @Test
    void transactionInputIsValidated() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "검증");
        String tomorrow = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))).plusDays(1).toString();

        List<Map<String, Object>> invalid = new ArrayList<>();
        Map<String, Object> future = new LinkedHashMap<>(cashIn(account, "1"));
        future.put("tradeDate", tomorrow);
        invalid.add(future);
        invalid.add(cashIn(account, "0"));
        invalid.add(cashIn(account, "-5"));
        invalid.add(cashIn(account, "1e3"));
        invalid.add(cashIn(account, "NaN"));
        invalid.add(cashIn(account, "0.12345678901"));
        invalid.add(buy(account, X, "0", "100"));
        invalid.add(buy(account, X, "1.5", "100")); // 소수 수량을 허용하지 않는 종목
        invalid.add(entry(account, "BUY", Map.of("currency", "KRW", "quantity", "1", "unitPrice", "1")));
        invalid.add(entry(account, "BUY", Map.of(
                "instrumentId", X.toString(), "currency", "USD", "quantity", "1", "unitPrice", "1")));
        invalid.add(entry(account, "BUY", Map.of(
                "instrumentId", "018f0000-0000-7000-8000-0000000fffff", "currency", "KRW", "quantity", "1",
                "unitPrice", "1")));
        invalid.add(entry(account, "NOT_A_TYPE", Map.of("currency", "KRW", "cashAmount", "1")));
        invalid.add(entry(account, "CASH_IN", Map.of("currency", "krw", "cashAmount", "1")));
        for (Map<String, Object> body : invalid) {
            ApiClient.Response response = record(alice, body);
            assertThat(response.status()).as(body.toString()).isEqualTo(400);
            assertThat(response.errorCode()).isEqualTo("INVALID_REQUEST");
        }
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).isEmpty();

        // 소수 수량을 허용하는 종목(USD ETF)은 소수로 살 수 있다.
        recordOk(alice, entry(account, "CASH_IN", Map.of("currency", "USD", "cashAmount", "80")));
        recordOk(alice, buy(account, US, "0.5", "100"));
        assertThat(quantityOf(alice, account, US.toString())).isEqualTo("0.5000000000");
        assertThat(quantityOf(alice, account, "USD")).isEqualTo("30.0000000000");
    }

    @Test
    void transactionsPageWithoutDuplicatesOrGapsAndCursorIsBoundToTheFilter() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "페이지");
        String other = createAccount(alice, "다른 계좌");
        List<String> created = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            Map<String, Object> body = new LinkedHashMap<>(cashIn(account, Integer.toString(i + 1)));
            // 날짜가 같은 거래가 섞이도록 5일에 걸쳐 넣는다.
            body.put("tradeDate", "2026-11-" + String.format("%02d", 10 + (i % 5)));
            created.add(recordOk(alice, body).data().path("transaction").path("entryId").asString());
        }
        recordOk(alice, cashIn(other, "999"));

        List<String> seen = new ArrayList<>();
        String cursor = null;
        String firstCursor = null;
        int pages = 0;
        do {
            ApiClient.Response page = alice.get(
                    "/transactions?accountId=" + account + "&limit=10" + (cursor == null ? "" : "&cursor=" + cursor));
            assertThat(page.status()).isEqualTo(200);
            page.data().path("items").forEach(item -> seen.add(item.path("entryId").asString()));
            cursor = page.data().path("nextCursor").isNull() ? null : page.data().path("nextCursor").asString();
            if (firstCursor == null) {
                firstCursor = cursor;
            }
            pages++;
            // 넘기는 중에 새 거래가 들어와도 이미 본 것이 다시 나오거나 빠지지 않는다.
            if (pages == 1) {
                recordOk(alice, cashIn(account, "5000"));
            }
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(seen).hasSize(25).doesNotHaveDuplicates();
        assertThat(new HashSet<>(seen)).isEqualTo(new HashSet<>(created));

        // 종목 거래에는 이름과 코드가 함께 온다(화면이 다시 찾지 않게). 현금 거래에는 없다.
        recordOk(alice, buy(account, X, "1", "1"));
        var trades = alice.get("/transactions?entryType=BUY&accountId=" + account).data().path("items");
        assertThat(trades).hasSize(1);
        assertThat(trades.get(0).path("symbol").asString()).isEqualTo("KHX");
        assertThat(trades.get(0).path("instrumentName").asString()).isEqualTo("가상종목 X");
        assertThat(alice.get("/transactions?entryType=CASH_IN&limit=1&accountId=" + account)
                .data().path("items").get(0).path("symbol").isNull()).isTrue();

        // 같은 cursor로 돌아가면 같은 결과다.
        ApiClient.Response again = alice.get("/transactions?accountId=" + account + "&limit=10&cursor=" + firstCursor);
        assertThat(again.data().path("items").get(0).path("entryId").asString()).isEqualTo(seen.get(10));

        // 다른 필터·다른 사용자에게는 cursor를 다시 쓸 수 없다.
        assertThat(alice.get("/transactions?accountId=" + other + "&limit=10&cursor=" + firstCursor).status())
                .isEqualTo(400);
        assertThat(alice.get("/transactions?limit=10&cursor=" + firstCursor).status()).isEqualTo(400);
        assertThat(loggedIn(verifiedUser()).get("/transactions?accountId=" + account + "&limit=10&cursor=" + firstCursor)
                        .status())
                .isEqualTo(400);
        assertThat(alice.get("/transactions?limit=101").status()).isEqualTo(400);
        assertThat(alice.get("/transactions?cursor=not-a-cursor").status()).isEqualTo(400);
        // 기간 필터는 [from, to)다.
        assertThat(alice.get("/transactions?accountId=" + account + "&from=2026-11-10&to=2026-11-11&limit=100")
                        .data()
                        .path("items"))
                .hasSize(5);
    }

    @Test
    void accountFieldsAreValidatedAndAccountNumberColumnDoesNotExist() {
        ApiClient alice = loggedIn(verifiedUser());

        assertThat(alice.send("POST", "/accounts", Map.of("name", " "), Map.of("Idempotency-Key", key())).status())
                .isEqualTo(400);
        assertThat(alice.send("POST", "/accounts", Map.of("name", "가".repeat(41)), Map.of("Idempotency-Key", key()))
                        .status())
                .isEqualTo(400);
        assertThat(alice.send("POST", "/accounts", Map.of("name", "ok", "memo", "가".repeat(201)),
                                Map.of("Idempotency-Key", key()))
                        .status())
                .isEqualTo(400);
        assertThat(alice.post("/accounts", Map.of("name", "키 없음")).status()).isEqualTo(400);

        ApiClient.Response created = alice.send(
                "POST", "/accounts",
                Map.of("name", "  연금 계좌  ", "institutionLabel", "LS증권 위탁", "memo", "장기",
                        "tradeAffectsCashDefault", false),
                Map.of("Idempotency-Key", key()));
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.data().path("name").asString()).isEqualTo("연금 계좌");
        assertThat(created.data().path("tradeAffectsCashDefault").asBoolean()).isFalse();
        String id = created.data().path("id").asString();
        String etag = created.headers().firstValue("ETag").orElseThrow();

        assertThat(alice.send("PATCH", "/accounts/" + id, Map.of("ownerUserId", "x"), Map.of("If-Match", etag)).status())
                .isEqualTo(400);
        assertThat(alice.send("PATCH", "/accounts/" + id, Map.of("status", "DELETED"), Map.of("If-Match", etag)).status())
                .isEqualTo(400);
        assertThat(alice.send("PATCH", "/accounts/" + id, Map.of("name", "새 이름"), Map.of()).status()).isEqualTo(428);
        ApiClient.Response renamed =
                alice.send("PATCH", "/accounts/" + id, Map.of("name", "새 이름"), Map.of("If-Match", etag));
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.data().path("institutionLabel").asString()).isEqualTo("LS증권 위탁");
        assertThat(alice.send("PATCH", "/accounts/" + id, Map.of("name", "또"), Map.of("If-Match", etag)).status())
                .isEqualTo(412);

        // 계좌번호를 담을 컬럼이 없다(SPEC 6장: 계좌번호는 받지 않는다).
        assertThat(jdbc.sql("""
                                SELECT COUNT(*) FROM information_schema.columns
                                WHERE table_schema = DATABASE() AND table_name = 'asset_account'
                                  AND column_name LIKE '%number%'
                                """)
                        .query(Integer.class)
                        .single())
                .isZero();
    }

    @Test
    void deletingAnAccountNeedsRecentReauthenticationAndRemovesItsLedger() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "지울 계좌");
        String kept = createAccount(alice, "남길 계좌");
        recordOk(alice, cashIn(account, "100"));
        recordOk(alice, buy(account, X, "1", "10"));
        recordOk(alice, cashIn(kept, "55"));
        String etag = alice.get("/accounts/" + account).headers().firstValue("ETag").orElseThrow();

        ApiClient.Response withoutReauth = alice.send("DELETE", "/accounts/" + account, null, Map.of("If-Match", etag));
        assertThat(withoutReauth.status()).isEqualTo(403);
        assertThat(withoutReauth.errorCode()).isEqualTo("REAUTHENTICATION_REQUIRED");
        assertThat(alice.send("DELETE", "/accounts/" + account, null, Map.of()).status()).isEqualTo(428);

        assertThat(alice.post("/reauthentications", Map.of("password", PASSWORD)).status()).isEqualTo(201);
        assertThat(alice.send("DELETE", "/accounts/" + account, null, Map.of("If-Match", "\"v9\"")).status())
                .isEqualTo(412);
        assertThat(alice.send("DELETE", "/accounts/" + account, null, Map.of("If-Match", etag)).status())
                .isEqualTo(204);

        assertThat(alice.get("/accounts/" + account).status()).isEqualTo(404);
        assertThat(alice.get("/transactions").data().path("items")).hasSize(1);
        assertThat(alice.get("/asset-slots").data().path("items")).hasSize(1);
        assertThat(quantityOf(alice, kept, "KRW")).isEqualTo("55.0000000000");

        // 재인증은 5분 동안만 유효하다.
        clock.advance(java.time.Duration.ofMinutes(6));
        String keptEtag = alice.get("/accounts/" + kept).headers().firstValue("ETag").orElseThrow();
        assertThat(alice.send("DELETE", "/accounts/" + kept, null, Map.of("If-Match", keptEtag)).errorCode())
                .isEqualTo("REAUTHENTICATION_REQUIRED");
    }

    @Test
    void instrumentSearchFindsBySymbolPrefixOrNameAndNeedsALogin() {
        ApiClient alice = loggedIn(verifiedUser());

        JsonNode bySymbol = alice.get("/instruments?market=XKRX&q=KHX").data().path("items");
        assertThat(bySymbol).hasSize(1);
        assertThat(bySymbol.get(0).path("id").asString()).isEqualTo(X.toString());
        assertThat(bySymbol.get(0).path("currency").asString()).isEqualTo("KRW");
        assertThat(alice.get("/instruments?q=Virtual").data().path("items").get(0).path("market").asString())
                .isEqualTo("XNAS");
        // LIKE 특수문자는 글자 그대로 찾는다.
        // 이름에만 들어 있는 종목(AAQQ)보다 코드가 같은 종목(ZZQQ)이 먼저다.
        for (String[] row : new String[][] {{"AAQQ", "Leveraged ZZQQ Fund"}, {"ZZQQ1", "Other"}, {"ZZQQ", "Exact"}}) {
            jdbc.sql("""
                            INSERT IGNORE INTO instrument (id, created_at, updated_at, venue_mic, symbol, currency,
                                asset_type, name, isin, fractional_allowed, valid_from)
                            VALUES (UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 'XNAS', ?, 'USD', 'STOCK', ?,
                                NULL, FALSE, '2026-01-01')
                            """)
                    .params(row[0], row[1])
                    .update();
        }
        assertThat(alice.get("/instruments?q=zzqq").data().path("items").valueStream()
                .map(item -> item.path("symbol").asString())).containsExactly("ZZQQ", "ZZQQ1", "AAQQ");
        assertThat(alice.get("/instruments?q=%25").data().path("items")).isEmpty();
        assertThat(browser().get("/instruments?q=KHX").status()).isEqualTo(401);
    }
}
