package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.admin.support.TestAccounts;
import com.kharmine.admin.support.TestAccounts.Account;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.TransactionInput;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.domain.ledger.LedgerLine;
import com.kharmine.common.testsupport.KharmineMySql;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 시세 현황·매핑 화면 (admin WEB 2.7, SPEC A10): AT-61, AT-62. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "SESSION_COOKIE_SECURE=false",
            // 운영자 시세 키는 비밀 저장소 참조로만 들어온다. 어떤 화면에도 나오면 안 된다(AT-61).
            "MARKET_DATA_APP_KEY_REF=secret-ref-appkey-should-never-render",
            "MARKET_DATA_APP_SECRET_REF=secret-ref-appsecret-should-never-render"
        })
class AdminMarketDataIT {

    private static final String QUANTITY = "987654321";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @LocalServerPort
    int port;

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    OperatorProvisioningService operatorProvisioning;

    @Autowired
    LoginRateLimiter loginRateLimiter;

    @Autowired
    AssetAccountService assetAccounts;

    @Autowired
    LedgerService ledger;

    @Autowired
    JdbcClient jdbc;

    TestAccounts accounts;

    @BeforeEach
    void setUp() {
        loginRateLimiter.reset();
        accounts = new TestAccounts(provisioning, operatorProvisioning, jdbc, port);
    }

    /** 제공자 코드가 없는 새 종목을 만들고 한 사용자가 아주 큰 수량으로 보유하게 한다. */
    private record Holding(UUID instrumentId, String symbol, Account holder, String accountName) {
    }

    private Holding heldUnmappedInstrument(String name) {
        UUID instrumentId = UUID.randomUUID();
        String symbol = "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 7).toUpperCase();
        jdbc.sql("""
                        INSERT INTO instrument (id, created_at, updated_at, venue_mic, symbol, currency, asset_type, name,
                            isin, fractional_allowed, valid_from)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 'XKRX', ?, 'KRW', 'STOCK', ?, NULL, FALSE, '2026-01-01')
                        """)
                .params(UuidV7.toBytes(instrumentId), symbol, name)
                .update();
        Account holder = accounts.account(false);
        String accountName = "비밀계좌" + symbol;
        UUID account = assetAccounts.create(holder.id(), accountName, null, null, false).id();
        ledger.record(holder.id(), new TransactionInput(account, new LedgerLine(EntryType.OPENING_POSITION,
                LocalDate.parse("2026-12-01"), instrumentId, "KRW", new BigDecimal(QUANTITY), null, null, null, null,
                false, null, null), null));
        return new Holding(instrumentId, symbol, holder, accountName);
    }

    @Test
    @DisplayName("AT-61 시세 현황·지연·매핑 화면 어디에도 시세 키·토큰·사용자 금액·보유가 없다")
    void at61_noSecretsOrUserFinancialsOnMarketDataScreens() {
        Holding held = heldUnmappedInstrument("가상전자 우선주");
        AdminBrowser admin = accounts.signedIn(accounts.account(true));

        String status = admin.get("/admin/market-data").body();
        String stale = admin.get("/admin/market-data/stale").body();
        String unmapped = admin.get("/admin/market-data/unmapped").body();
        assertThat(status).contains("MOCK", "모의 시세");
        // 보유 중인데 가격·제공자 코드가 없는 종목은 종목 정보로만 보인다.
        assertThat(stale).contains(held.symbol(), "가격 없음(MISSING)");
        assertThat(unmapped).contains(held.symbol(), "보유 종목 · 코드 없음");
        for (String body : new String[] {status, stale, unmapped}) {
            assertThat(body).doesNotContain(
                    "secret-ref-appkey-should-never-render", "secret-ref-appsecret-should-never-render",
                    QUANTITY, "987,654,321", held.holder().email(), held.holder().nickname(), held.accountName());
        }
    }

    @Test
    @DisplayName("AT-62 매핑 수동 처리는 batch:configure가 없으면 거부되고, 이름이 비슷해도 자동으로 연결하지 않는다")
    void at62_mappingNeedsConfigurePermissionAndIsNeverAutomatic() {
        Holding held = heldUnmappedInstrument("가상전자");
        // 이름이 같은 다른 종목이 이미 코드에 연결돼 있어도, 이 종목은 자동으로 연결되지 않는다.
        Holding twin = heldUnmappedInstrument("가상전자");
        UUID provider = jdbc.sql("SELECT id FROM market_data_provider WHERE active = TRUE ORDER BY code LIMIT 1")
                .query((rs, n) -> UuidV7.fromBytes(rs.getBytes(1))).single();
        jdbc.sql("""
                        INSERT INTO provider_instrument_map (provider_id, provider_instrument_id, instrument_id, valid_from)
                        VALUES (?, ?, ?, '2026-01-01')
                        """)
                .params(UuidV7.toBytes(provider), "CODE-" + twin.symbol(), UuidV7.toBytes(twin.instrumentId()))
                .update();
        jdbc.sql("""
                        INSERT INTO instrument_mapping_issue (id, created_at, updated_at, version, provider_id, issue_type,
                            instrument_id, candidates, status)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, 'AMBIGUOUS', ?,
                            JSON_ARRAY(JSON_OBJECT('code', ?, 'name', '가상전자')), 'OPEN')
                        """)
                .params(UuidV7.toBytes(UUID.randomUUID()), UuidV7.toBytes(provider), UuidV7.toBytes(held.instrumentId()),
                        "CODE-" + twin.symbol())
                .update();

        AdminBrowser batchOperator = accounts.signedIn(accounts.accountWithRole("BATCH_OPERATOR"));
        TestAccounts.reauthenticate(batchOperator);
        String page = batchOperator.get("/admin/market-data/unmapped").body();
        assertThat(page).contains(held.symbol(), "AMBIGUOUS", "batch:configure 필요").doesNotContain("name=\"providerInstrumentId\"");
        assertThat(batchOperator.submit("/admin/market-data/unmapped", "/admin/market-data/mappings", Map.of(
                "instrumentId", held.instrumentId().toString(), "action", "MAP",
                "providerInstrumentId", "CODE-X", "reason", "x")).status()).isEqualTo(403);
        assertThat(activeCodes(held.instrumentId())).isZero();
        assertThat(issueStatus(held.instrumentId())).isEqualTo("OPEN");

        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        // 재인증 전에는 처리하지 않는다.
        AdminBrowser.Page early = admin.submit("/admin/market-data/unmapped", "/admin/market-data/mappings", Map.of(
                "instrumentId", held.instrumentId().toString(), "action", "MAP",
                "providerInstrumentId", "CODE-" + held.symbol(), "reason", "확인 후 연결"));
        assertThat(URLDecoder.decode(early.location(), StandardCharsets.UTF_8)).contains("/admin/reauthenticate");
        TestAccounts.reauthenticate(admin);

        // 다른 종목에 연결된 코드는 쓸 수 없다.
        admin.submit("/admin/market-data/unmapped", "/admin/market-data/mappings", Map.of(
                "instrumentId", held.instrumentId().toString(), "action", "MAP",
                "providerInstrumentId", "CODE-" + twin.symbol(), "reason", "확인 후 연결"));
        assertThat(admin.get("/admin/market-data/unmapped").body()).contains("이미 다른 종목에 연결돼 있습니다");
        assertThat(activeCodes(held.instrumentId())).isZero();

        admin.submit("/admin/market-data/unmapped", "/admin/market-data/mappings", Map.of(
                "instrumentId", held.instrumentId().toString(), "action", "MAP",
                "providerInstrumentId", "CODE-" + held.symbol(), "reason", "확인 후 연결"));
        assertThat(admin.get("/admin/market-data/unmapped").body()).contains("매핑을 처리했습니다.");
        assertThat(activeCodes(held.instrumentId())).isEqualTo(1);
        assertThat(issueStatus(held.instrumentId())).isEqualTo("MAPPED");
        assertThat(accounts.auditCount("MARKET_DATA_MAPPING_MAP", held.instrumentId())).isEqualTo(1);

        // 지원 안 함: 평가에서 그 종목만 빠지도록 표시한다.
        Holding unsupported = heldUnmappedInstrument("해외 비상장");
        admin.submit("/admin/market-data/unmapped", "/admin/market-data/mappings", Map.of(
                "instrumentId", unsupported.instrumentId().toString(), "action", "UNSUPPORTED", "reason", "제공자 미지원 시장"));
        assertThat(issueStatus(unsupported.instrumentId())).isEqualTo("UNSUPPORTED");
        assertThat(accounts.auditCount("MARKET_DATA_MAPPING_UNSUPPORTED", unsupported.instrumentId())).isEqualTo(1);
    }

    private int activeCodes(UUID instrumentId) {
        return jdbc.sql("SELECT COUNT(*) FROM provider_instrument_map WHERE instrument_id = ? AND valid_to IS NULL")
                .param(UuidV7.toBytes(instrumentId)).query(Integer.class).single();
    }

    private String issueStatus(UUID instrumentId) {
        return jdbc.sql("""
                        SELECT status FROM instrument_mapping_issue WHERE instrument_id = ?
                        ORDER BY updated_at DESC LIMIT 1
                        """)
                .param(UuidV7.toBytes(instrumentId)).query(String.class).single();
    }
}
