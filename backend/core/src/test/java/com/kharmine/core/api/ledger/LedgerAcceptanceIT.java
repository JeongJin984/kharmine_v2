package com.kharmine.core.api.ledger;

import static com.kharmine.core.support.LedgerFixture.X;
import static com.kharmine.core.support.LedgerFixture.Y;
import static com.kharmine.core.support.LedgerFixture.Z;
import static com.kharmine.core.support.LedgerFixture.buy;
import static com.kharmine.core.support.LedgerFixture.cashIn;
import static com.kharmine.core.support.LedgerFixture.createAccount;
import static com.kharmine.core.support.LedgerFixture.entry;
import static com.kharmine.core.support.LedgerFixture.key;
import static com.kharmine.core.support.LedgerFixture.record;
import static com.kharmine.core.support.LedgerFixture.recordOk;
import static com.kharmine.core.support.LedgerFixture.sell;
import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.core.support.ApiClient;
import com.kharmine.core.support.ApiIntegrationTest;
import com.kharmine.core.support.LedgerFixture;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** M2 계좌·원장 인수 테스트: AT-12, 30~35, 54, 그리고 계좌에 대한 AT-05·06 (TEST 4장). */
class LedgerAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Autowired
    LedgerService ledger;

    @Autowired
    AccountProvisioningService provisioning;

    @BeforeEach
    void instruments() {
        LedgerFixture.ensureInstruments(jdbc);
    }

    /** 계좌 상세의 보유를 "종목 ID 또는 통화 → 수량"으로. */
    private static Map<String, BigDecimal> holdings(ApiClient client, String accountId) {
        Map<String, BigDecimal> result = new HashMap<>();
        for (JsonNode holding : client.get("/accounts/" + accountId).data().path("holdings")) {
            String keyName = holding.path("kind").asString().equals("CASH")
                    ? holding.path("currency").asString()
                    : holding.path("instrumentId").asString();
            // 응답의 수량은 Decimal 문자열이다.
            assertThat(holding.path("quantity").isString()).isTrue();
            result.put(keyName, new BigDecimal(holding.path("quantity").asString()));
        }
        return result;
    }

    private static void assertQuantity(Map<String, BigDecimal> holdings, Object key, String expected) {
        assertThat(holdings.get(key.toString())).as(key.toString()).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("AT-12 보유 = 원장 합계 (캐시를 다시 만들어도 같음)")
    void at12_holdingsEqualLedgerSumEvenAfterRebuild() {
        ApiClient alice = loggedIn(verifiedUser());
        String[] accounts = LedgerFixture.userALedger(alice);

        Map<String, BigDecimal> first = holdings(alice, accounts[0]);
        assertQuantity(first, X, "90");
        assertQuantity(first, Z, "20");
        assertQuantity(first, "KRW", "0");
        Map<String, BigDecimal> second = holdings(alice, accounts[1]);
        assertQuantity(second, Y, "50");
        assertQuantity(second, "KRW", "1000000");

        // 캐시를 일부러 망가뜨린 뒤 검증·재생성하면 원장 값으로 돌아온다.
        UUID userId = UUID.fromString(alice.get("/me").data().path("id").asString());
        jdbc.sql("""
                        UPDATE holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id
                        SET h.quantity = 12345 WHERE s.account_id = ? AND s.kind = 'SECURITY'
                        """)
                .param(UuidV7.toBytes(UUID.fromString(accounts[0])))
                .update();
        jdbc.sql("""
                        DELETE h FROM holding_current h JOIN asset_slot s ON s.id = h.asset_slot_id
                        WHERE s.account_id = ? AND s.kind = 'CASH'
                        """)
                .param(UuidV7.toBytes(UUID.fromString(accounts[0])))
                .update();
        assertThat(ledger.verifyAndRebuildHoldings(userId, UUID.fromString(accounts[0]))).isEqualTo(3);
        assertThat(holdings(alice, accounts[0])).isEqualTo(first);
        // 맞는 캐시는 고칠 것이 없다.
        assertThat(ledger.verifyAndRebuildHoldings(userId, UUID.fromString(accounts[0]))).isZero();
        assertThat(ledger.verifyAndRebuildHoldings(userId, UUID.fromString(accounts[1]))).isZero();
    }

    @Test
    @DisplayName("AT-30 같은 멱등키로 거래 입력 2번 → 1건")
    void at30_sameIdempotencyKeyRecordsOnce() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "멱등 계좌");
        Map<String, Object> body = cashIn(account, "1000");
        String idempotencyKey = key();

        ApiClient.Response first = alice.send("POST", "/transactions", body, Map.of("Idempotency-Key", idempotencyKey));
        ApiClient.Response second = alice.send("POST", "/transactions", body, Map.of("Idempotency-Key", idempotencyKey));

        assertThat(first.status()).isEqualTo(201);
        assertThat(second.status()).isEqualTo(201);
        assertThat(second.data().path("transaction").path("entryId"))
                .isEqualTo(first.data().path("transaction").path("entryId"));
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(1);
        assertQuantity(holdings(alice, account), "KRW", "1000");

        // 키가 없으면 받지 않는다.
        assertThat(alice.post("/transactions", body).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("AT-54 멱등키: 동시 요청은 1건, 다른 내용은 409")
    void at54_idempotencyKeyUnderConcurrencyAndWithDifferentContent() throws Exception {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "동시 계좌");
        Map<String, Object> body = cashIn(account, "500");
        String idempotencyKey = key();
        // CSRF 토큰을 미리 받아 두고, 같은 세션으로 동시에 보낸다.
        String csrf = alice.csrfToken();

        int parallel = 6;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(parallel);
        try {
            List<Future<ApiClient.Response>> futures = new ArrayList<>();
            for (int i = 0; i < parallel; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return alice.sendPrepared("POST", "/transactions", body,
                            Map.of("Idempotency-Key", idempotencyKey, "X-CSRF-TOKEN", csrf));
                }));
            }
            start.countDown();
            Set<String> entryIds = new HashSet<>();
            for (Future<ApiClient.Response> future : futures) {
                ApiClient.Response response = future.get(30, TimeUnit.SECONDS);
                assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
                entryIds.add(response.data().path("transaction").path("entryId").asString());
            }
            assertThat(entryIds).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(1);
        assertQuantity(holdings(alice, account), "KRW", "500");

        ApiClient.Response different = alice.send(
                "POST", "/transactions", cashIn(account, "501"), Map.of("Idempotency-Key", idempotencyKey));
        assertThat(different.status()).isEqualTo(409);
        assertThat(different.errorCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertQuantity(holdings(alice, account), "KRW", "500");

        // 같은 키라도 다른 사용자의 것은 서로 무관하다.
        ApiClient bob = loggedIn(verifiedUser());
        String bobAccount = createAccount(bob, "밥 계좌");
        assertThat(bob.send("POST", "/transactions", cashIn(bobAccount, "7"), Map.of("Idempotency-Key", idempotencyKey))
                        .status())
                .isEqualTo(201);
    }

    @Test
    @DisplayName("AT-31 정정하면 최신 리비전만 합산")
    void at31_correctionCountsOnlyTheLatestRevision() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "정정 계좌");
        recordOk(alice, cashIn(account, "10000000"));
        ApiClient.Response bought = recordOk(alice, buy(account, X, "90", "50000"));
        String entryId = bought.data().path("transaction").path("entryId").asString();
        String etag = bought.headers().firstValue("ETag").orElseThrow();
        assertQuantity(holdings(alice, account), X, "90");
        assertQuantity(holdings(alice, account), "KRW", "5500000");

        // 버전 없이·낡은 버전으로는 정정할 수 없다.
        Map<String, Object> corrected = buy(account, X, "100", "40000");
        assertThat(alice.send("PATCH", "/transactions/" + entryId, corrected, Map.of()).status()).isEqualTo(428);
        assertThat(alice.send("PATCH", "/transactions/" + entryId, corrected, Map.of("If-Match", "\"v99\"")).status())
                .isEqualTo(412);

        ApiClient.Response patch = alice.send("PATCH", "/transactions/" + entryId, corrected, Map.of("If-Match", etag));
        assertThat(patch.status()).as(patch.body().toString()).isEqualTo(200);
        assertThat(patch.data().path("transaction").path("revisionNo").asInt()).isEqualTo(2);

        // 90주가 아니라 100주, 현금도 새 금액으로만 반영된다(이전 리비전이 중복 반영되지 않는다).
        assertQuantity(holdings(alice, account), X, "100");
        assertQuantity(holdings(alice, account), "KRW", "6000000");
        // 목록에는 최신 리비전 한 줄만 있다.
        JsonNode items = alice.get("/transactions?accountId=" + account + "&entryType=BUY").data().path("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("quantity").asString()).isEqualTo("100.0000000000");
        // 이력에는 두 리비전이 그대로 남는다.
        JsonNode revisions = alice.get("/transactions/" + entryId + "/revisions").data().path("items");
        assertThat(revisions).hasSize(2);
        assertThat(revisions.get(0).path("quantity").asString()).isEqualTo("90.0000000000");
        assertThat(revisions.get(1).path("quantity").asString()).isEqualTo("100.0000000000");
        // 같은 ETag를 다시 쓰면 거부된다.
        assertThat(alice.send("PATCH", "/transactions/" + entryId, corrected, Map.of("If-Match", etag)).status())
                .isEqualTo(412);
    }

    @Test
    @DisplayName("AT-32 삭제 리비전 → 합계 제외, 이력 유지")
    void at32_deletionIsARevisionExcludedFromTotals() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "삭제 계좌");
        recordOk(alice, cashIn(account, "10000000"));
        recordOk(alice, buy(account, X, "10", "1000"));
        ApiClient.Response second = recordOk(alice, buy(account, X, "5", "1000"));
        String entryId = second.data().path("transaction").path("entryId").asString();
        String etag = second.headers().firstValue("ETag").orElseThrow();
        assertQuantity(holdings(alice, account), X, "15");

        assertThat(alice.send("DELETE", "/transactions/" + entryId, null, Map.of("If-Match", etag)).status())
                .isEqualTo(204);

        assertQuantity(holdings(alice, account), X, "10");
        assertQuantity(holdings(alice, account), "KRW", "9990000");
        assertThat(alice.get("/transactions?accountId=" + account + "&entryType=BUY").data().path("items")).hasSize(1);
        JsonNode revisions = alice.get("/transactions/" + entryId + "/revisions").data().path("items");
        assertThat(revisions).hasSize(2);
        assertThat(revisions.get(0).path("deleted").asBoolean()).isFalse();
        assertThat(revisions.get(1).path("deleted").asBoolean()).isTrue();
        // 리비전 행은 지워지지 않았다.
        assertThat(jdbc.sql("SELECT COUNT(*) FROM ledger_entry_revision WHERE entry_id = ?")
                        .param(UuidV7.toBytes(UUID.fromString(entryId)))
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        // 이미 지운 거래는 다시 고치거나 지울 수 없다.
        assertThat(alice.send("DELETE", "/transactions/" + entryId, null, Map.of("If-Match", "\"v2\"")).status())
                .isEqualTo(404);
    }

    @Test
    @DisplayName("AT-33 보유보다 많은 SELL·음수로 만드는 변경은 거부")
    void at33_negativeHoldingIsRejected() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "음수 계좌");
        recordOk(alice, cashIn(account, "10000"));
        ApiClient.Response bought = recordOk(alice, buy(account, X, "10", "1000"));

        ApiClient.Response oversell = record(alice, sell(account, X, "11", "1000"));
        assertThat(oversell.status()).isEqualTo(422);
        assertThat(oversell.errorCode()).isEqualTo("NEGATIVE_HOLDING");
        // 가진 적 없는 종목도 팔 수 없다.
        assertThat(record(alice, sell(account, Y, "1", "1000")).errorCode()).isEqualTo("NEGATIVE_HOLDING");
        // 음수 수량으로 맞추는 조정도 받지 않는다.
        assertThat(record(alice, entry(account, "ADJUSTMENT", Map.of(
                                "instrumentId", X.toString(), "currency", "KRW", "adjustmentTarget", "-1",
                                "note", "잘못된 조정")))
                        .status())
                .isEqualTo(400);

        // 거부된 요청은 아무것도 남기지 않는다(전체 롤백).
        assertQuantity(holdings(alice, account), X, "10");
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(2);

        // 전량 매도는 된다. 그 뒤 매수 거래를 지우면 음수가 되므로 거부된다.
        recordOk(alice, sell(account, X, "10", "1000"));
        assertQuantity(holdings(alice, account), X, "0");
        String buyEntry = bought.data().path("transaction").path("entryId").asString();
        ApiClient.Response deleteBuy = alice.send(
                "DELETE", "/transactions/" + buyEntry, null,
                Map.of("If-Match", bought.headers().firstValue("ETag").orElseThrow()));
        assertThat(deleteBuy.status()).isEqualTo(422);
        assertThat(deleteBuy.errorCode()).isEqualTo("NEGATIVE_HOLDING");
        assertQuantity(holdings(alice, account), X, "0");
    }

    @Test
    @DisplayName("AT-34 ADJUSTMENT는 차이만큼 원장에 기록 (90 → 100이면 +10)")
    void at34_adjustmentRecordsTheDifference() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "조정 계좌");
        recordOk(alice, entry(account, "OPENING_POSITION", Map.of(
                "instrumentId", X.toString(), "currency", "KRW", "quantity", "90")));

        ApiClient.Response adjusted = recordOk(alice, entry(account, "ADJUSTMENT", Map.of(
                "instrumentId", X.toString(), "currency", "KRW", "adjustmentTarget", "100", "note", "실제 잔고와 맞춤")));

        JsonNode transaction = adjusted.data().path("transaction");
        assertThat(transaction.path("quantity").asString()).isEqualTo("10.0000000000");
        assertThat(transaction.path("adjustmentTarget").asString()).isEqualTo("100.0000000000");
        assertQuantity(holdings(alice, account), X, "100");

        // 줄이는 조정은 음수 차이로 기록된다. 현금도 같은 방식이다.
        ApiClient.Response down = recordOk(alice, entry(account, "ADJUSTMENT", Map.of(
                "instrumentId", X.toString(), "currency", "KRW", "adjustmentTarget", "70", "note", "다시 맞춤")));
        assertThat(down.data().path("transaction").path("quantity").asString()).isEqualTo("-30.0000000000");
        assertQuantity(holdings(alice, account), X, "70");
        ApiClient.Response cash = recordOk(alice, entry(account, "ADJUSTMENT", Map.of(
                "currency", "KRW", "adjustmentTarget", "250000", "note", "현금 맞춤")));
        assertThat(cash.data().path("transaction").path("cashAmount").asString()).isEqualTo("250000.0000000000");
        assertQuantity(holdings(alice, account), "KRW", "250000");
        // 사유 없이는 조정할 수 없다.
        assertThat(record(alice, entry(account, "ADJUSTMENT", Map.of(
                                "instrumentId", X.toString(), "currency", "KRW", "adjustmentTarget", "1")))
                        .status())
                .isEqualTo(400);
    }

    @Test
    @DisplayName("AT-35 계좌 보관 → 입력 차단, 보관 해제 → 원장·보유 복귀·입력 가능, 21개째 해제 422")
    void at35_archiveBlocksInputAndUnarchiveRestores() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "보관할 계좌");
        recordOk(alice, cashIn(account, "1000"));
        recordOk(alice, buy(account, Z, "3", "100"));
        Map<String, BigDecimal> before = holdings(alice, account);
        String etag = alice.get("/accounts/" + account).headers().firstValue("ETag").orElseThrow();

        ApiClient.Response archived = alice.send(
                "PATCH", "/accounts/" + account, Map.of("status", "ARCHIVED"), Map.of("If-Match", etag));
        assertThat(archived.status()).isEqualTo(200);
        assertThat(archived.data().path("status").asString()).isEqualTo("ARCHIVED");

        ApiClient.Response blocked = record(alice, cashIn(account, "1"));
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.errorCode()).isEqualTo("ACCOUNT_ARCHIVED");
        // 이력과 보유는 남아 있다.
        assertThat(holdings(alice, account)).isEqualTo(before);
        assertThat(alice.get("/transactions?accountId=" + account).data().path("items")).hasSize(2);
        assertThat(alice.get("/accounts?status=ARCHIVED").data().path("items")).hasSize(1);
        assertThat(alice.get("/accounts?status=ACTIVE").data().path("items")).isEmpty();

        // 활성 계좌가 20개면 해제할 수 없다.
        for (int i = 0; i < 20; i++) {
            createAccount(alice, "계좌 " + i);
        }
        ApiClient.Response twentyFirst = alice.send(
                "POST", "/accounts", Map.of("name", "21번째"), Map.of("Idempotency-Key", key()));
        assertThat(twentyFirst.status()).isEqualTo(422);
        assertThat(twentyFirst.errorCode()).isEqualTo("ACCOUNT_LIMIT_EXCEEDED");
        String archivedEtag = archived.headers().firstValue("ETag").orElseThrow();
        ApiClient.Response overLimit = alice.send(
                "PATCH", "/accounts/" + account, Map.of("status", "ACTIVE"), Map.of("If-Match", archivedEtag));
        assertThat(overLimit.status()).isEqualTo(422);
        assertThat(overLimit.errorCode()).isEqualTo("ACCOUNT_LIMIT_EXCEEDED");

        // 하나를 보관해 자리를 만들면 해제되고, 원장·보유가 그대로 돌아오며 다시 입력할 수 있다.
        JsonNode other = alice.get("/accounts?status=ACTIVE").data().path("items").get(0);
        assertThat(alice.send("PATCH", "/accounts/" + other.path("id").asString(), Map.of("status", "ARCHIVED"),
                                Map.of("If-Match", "\"v" + other.path("version").asInt() + "\""))
                        .status())
                .isEqualTo(200);
        ApiClient.Response restored = alice.send(
                "PATCH", "/accounts/" + account, Map.of("status", "ACTIVE"), Map.of("If-Match", archivedEtag));
        assertThat(restored.status()).isEqualTo(200);
        assertThat(holdings(alice, account)).isEqualTo(before);
        recordOk(alice, cashIn(account, "1"));
        assertQuantity(holdings(alice, account), "KRW", "701");
    }

    @Test
    @DisplayName("AT-05·06 남의 계좌·거래는 404, 관리자도 마찬가지")
    void at05_at06_otherUsersLedgerIsNotFoundEvenForAnAdministrator() {
        ApiClient alice = loggedIn(verifiedUser());
        String account = createAccount(alice, "앨리스 계좌");
        ApiClient.Response trade = recordOk(alice, cashIn(account, "777"));
        String entryId = trade.data().path("transaction").path("entryId").asString();
        String missing = UUID.randomUUID().toString();

        ApiClient bob = loggedIn(verifiedUser());
        // 관리자는 운영자 계정이라 서비스에 로그인조차 할 수 없다(ADR 0039). 금융 API에 닿는 길이 없다.
        String adminEmail = uniqueEmail();
        operatorProvisioning.ensureActiveOperator(adminEmail, uniqueNickname(), PASSWORD);
        ApiClient admin = browser();
        ApiClient.Response adminLogin = admin.post("/sessions", Map.of("email", adminEmail, "password", PASSWORD));
        assertThat(adminLogin.status()).isEqualTo(401);
        assertThat(adminLogin.errorCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(admin.get("/accounts/" + account).status()).isEqualTo(401);

        for (ApiClient intruder : List.of(bob)) {
            ApiClient.Response read = intruder.get("/accounts/" + account);
            assertThat(read.status()).isEqualTo(404);
            // 남의 것과 없는 것을 구분할 수 없다.
            assertThat(read.body().path("error")).isEqualTo(intruder.get("/accounts/" + missing).body().path("error"));
            assertThat(intruder.get("/accounts").data().path("items")).isEmpty();
            assertThat(intruder.get("/transactions").data().path("items")).isEmpty();
            assertThat(intruder.get("/transactions?accountId=" + account).data().path("items")).isEmpty();
            assertThat(intruder.get("/asset-slots").data().path("items")).isEmpty();
            assertThat(intruder.get("/asset-slots?accountId=" + account).status()).isEqualTo(404);
            assertThat(intruder.get("/transactions/" + entryId + "/revisions").status()).isEqualTo(404);
            assertThat(record(intruder, cashIn(account, "1")).status()).isEqualTo(404);
            assertThat(intruder.send("POST", "/transactions/previews", cashIn(account, "1"), Map.of()).status())
                    .isEqualTo(404);
            assertThat(intruder.send("PATCH", "/transactions/" + entryId, cashIn(account, "1"),
                                    Map.of("If-Match", "\"v1\""))
                            .status())
                    .isEqualTo(404);
            assertThat(intruder.send("DELETE", "/transactions/" + entryId, null, Map.of("If-Match", "\"v1\"")).status())
                    .isEqualTo(404);
            assertThat(intruder.send("PATCH", "/accounts/" + account, Map.of("name", "빼앗기"),
                                    Map.of("If-Match", "\"v0\""))
                            .status())
                    .isEqualTo(404);
            assertThat(intruder.send("DELETE", "/accounts/" + account, null, Map.of("If-Match", "\"v0\"")).status())
                    .isEqualTo(404);
        }
        // 앨리스의 데이터는 그대로다.
        assertQuantity(holdings(alice, account), "KRW", "777");
        assertThat(alice.get("/accounts/" + account).data().path("account").path("name").asString())
                .isEqualTo("앨리스 계좌");
        // 응답에 소유자 ID가 없다.
        assertThat(alice.get("/accounts/" + account).body().toString()).doesNotContain("ownerUserId");
    }
}
