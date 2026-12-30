package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.admin.support.AdminBrowser.Page;
import com.kharmine.admin.support.TestAccounts;
import com.kharmine.admin.support.TestAccounts.Account;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.identity.Totp;
import com.kharmine.common.testsupport.KharmineMySql;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 운영자 2단계 인증 (admin SPEC A1, ADR 0018). 실제 MySQL·HTTP·세션으로 돈다. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"SESSION_COOKIE_SECURE=false", "ADMIN_MFA_REQUIRED=true"})
class AdminMfaIT {

    private static final Pattern MANUAL_KEY = Pattern.compile("id=\"manual-key\">([A-Z2-7 ]+)<");
    private static final Pattern RECOVERY_CODE = Pattern.compile("<code>((?:[A-Z2-7]{4}-){3}[A-Z2-7]{4})</code>");
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) throws IOException {
        KharmineMySql.register(registry);
        Path key = Files.createTempFile("mfa-key", null);
        key.toFile().deleteOnExit();
        Files.writeString(key, "test-only-" + "k".repeat(40));
        registry.add("ADMIN_MFA_KEY_REF", () -> "file:" + key);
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
    JdbcClient jdbc;

    TestAccounts accounts;

    private record Enrolled(AdminBrowser browser, byte[] secret, List<String> recoveryCodes) {
    }

    @BeforeEach
    void setUp() {
        loginRateLimiter.reset();
        accounts = new TestAccounts(provisioning, operatorProvisioning, jdbc, port);
    }

    @Test
    @DisplayName("비밀번호만 통과한 세션은 어떤 Admin 화면도 열거나 바꿀 수 없다")
    void aPasswordAloneOpensNothing() {
        Account operator = accounts.account(true);
        Account target = accounts.account(false);
        AdminBrowser browser = accounts.signedIn(operator);

        for (String path : List.of("/admin", "/admin/", "/admin/users", "/admin/users/" + target.id(), "/admin/groups",
                "/admin/jobs", "/admin/audit-logs", "/admin/sessions", "/admin/market-data", "/admin/unknown")) {
            assertRedirect(browser.get(path), "/admin/mfa");
        }
        String csrf = AdminBrowser.csrf(browser.get("/admin/reauthenticate").body());
        assertRedirect(browser.post("/admin/users/" + target.id() + "/suspend", Map.of("reason", "우회"), csrf),
                "/admin/mfa");
        assertThat(accounts.accountStatus(target.id())).isEqualTo("ACTIVE");
        assertThat(browser.post("/admin/mfa", Map.of("code", "000000"), null).status()).isEqualTo(403);
    }

    @Test
    @DisplayName("운영 권한이 없는 운영자에게는 등록 화면을 주지 않는다")
    void operatorsWithoutAdminAccessAreRefused() {
        AdminBrowser member = accounts.signedIn(accounts.operatorWithoutGroups());
        assertThat(member.get("/admin").status()).isEqualTo(403);
        assertThat(member.get("/admin/mfa").status()).isEqualTo(403);
        assertThat(member.get("/admin/mfa/setup").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("등록에는 비밀번호 재확인과 맞는 코드가 필요하고, 비밀·복구 코드는 평문으로 저장되지 않는다")
    void enrollmentNeedsPasswordAndCode() {
        Account operator = accounts.account(true);
        AdminBrowser browser = accounts.signedIn(operator);
        assertRedirect(browser.get("/admin/mfa"), "/admin/mfa/setup");
        assertThat(browser.get("/admin/mfa/setup").location())
                .endsWith("/admin/reauthenticate?returnTo=/admin/mfa/setup");

        TestAccounts.reauthenticate(browser);
        Page wrong = browser.submit("/admin/mfa/setup", "/admin/mfa/setup", Map.of("code", "12345"));
        assertThat(wrong.status()).isEqualTo(401);
        assertRedirect(browser.get("/admin"), "/admin/mfa");

        Enrolled enrolled = enroll(browser);
        assertThat(enrolled.recoveryCodes()).hasSize(10).doesNotHaveDuplicates();
        assertThat(browser.get("/admin").status()).isEqualTo(200);
        assertThat(browser.get("/admin/mfa").body()).contains("10개").doesNotContain(enrolled.recoveryCodes().get(0));
        assertThat(accounts.auditCount("MFA_ENROLL", operator.id())).isEqualTo(1);

        byte[] stored = jdbc.sql("SELECT secret_ciphertext FROM operator_mfa WHERE operator_id = ?")
                .param(UuidV7.toBytes(operator.id())).query(byte[].class).single();
        assertThat(java.util.HexFormat.of().formatHex(stored))
                .doesNotContain(java.util.HexFormat.of().formatHex(enrolled.secret()));
        assertThat(jdbc.sql("SELECT code_hash FROM operator_mfa_recovery_code WHERE operator_id = ?")
                .param(UuidV7.toBytes(operator.id())).query(String.class).list())
                .hasSize(10).allMatch(hash -> hash.matches("[0-9a-f]{64}"));
    }

    @Test
    @DisplayName("다음 로그인은 코드를 묻고, 쓴 코드는 다시 쓸 수 없다. 비밀번호를 알아도 새로 등록할 수 없다")
    void laterLoginsNeedAFreshCode() {
        Account operator = accounts.account(true);
        Enrolled enrolled = enroll(reauthenticated(operator));

        AdminBrowser second = reauthenticated(operator);
        assertRedirect(second.get("/admin/mfa/setup"), "/admin/mfa");
        assertRedirect(second.post("/admin/mfa/setup", Map.of("code", code(enrolled.secret())),
                AdminBrowser.csrf(second.get("/admin/mfa").body())), "/admin/mfa");

        allowAnyStep(operator);
        String code = code(enrolled.secret());
        assertRedirect(verify(second, code), "/admin");
        assertThat(second.get("/admin/users").status()).isEqualTo(200);

        AdminBrowser third = accounts.signedIn(operator);
        assertThat(verify(third, code).status()).isEqualTo(401);
        assertRedirect(third.get("/admin"), "/admin/mfa");
    }

    @Test
    @DisplayName("틀린 코드는 15분에 10번까지다. 넘으면 맞는 코드도 받지 않는다")
    void wrongCodesAreLimited() {
        Account operator = accounts.account(true);
        Enrolled enrolled = enroll(reauthenticated(operator));
        allowAnyStep(operator);
        AdminBrowser attacker = accounts.signedIn(operator);
        for (int i = 0; i < 10; i++) {
            assertThat(verify(attacker, "wrong" + i).body()).contains("INVALID_CREDENTIALS");
        }
        assertThat(verify(accounts.signedIn(operator), code(enrolled.secret())).body()).contains("RATE_LIMITED");
    }

    @Test
    @DisplayName("복구 코드는 한 번만 쓸 수 있고, 그 뒤 다시 등록하면 옛 코드와 다른 세션이 끊긴다")
    void recoveryCodesWorkOnceAndReenrollmentReplacesEverything() {
        Account operator = accounts.account(true);
        Enrolled old = enroll(reauthenticated(operator));
        String recovery = old.recoveryCodes().get(0);

        AdminBrowser browser = accounts.signedIn(operator);
        assertRedirect(verify(browser, recovery.toLowerCase(java.util.Locale.ROOT)), "/admin/mfa");
        assertThat(browser.get("/admin/mfa").body()).contains("9개");
        assertThat(accounts.auditCount("MFA_RECOVERY_CODE_USED", operator.id())).isEqualTo(1);
        assertThat(verify(accounts.signedIn(operator), recovery).status()).isEqualTo(401);

        TestAccounts.reauthenticate(browser);
        Enrolled renewed = enroll(browser);
        assertThat(browser.get("/admin").status()).isEqualTo(200);
        assertRedirect(old.browser().get("/admin"), "/admin/login");
        AdminBrowser next = accounts.signedIn(operator);
        assertThat(verify(next, old.recoveryCodes().get(1)).status()).isEqualTo(401);
        assertRedirect(verify(next, renewed.recoveryCodes().get(0)), "/admin/mfa");
    }

    @Test
    @DisplayName("다른 관리자가 초기화하면 세션이 끊기고 새로 등록한다. 본인 것은 초기화할 수 없다")
    void anotherAdministratorCanReset() {
        Account locked = accounts.account(true);
        Enrolled lost = enroll(reauthenticated(locked));
        Account helper = accounts.account(true);
        AdminBrowser admin = reauthenticated(helper);
        enroll(admin);

        String page = "/admin/operators/" + locked.id();
        assertThat(admin.get(page).body()).contains("2단계 인증 초기화");
        admin.submit(page, page + "/mfa-reset", Map.of("reason", "휴대폰 분실, 본인 확인함"));
        assertThat(accounts.auditCount("MFA_RESET", locked.id())).isEqualTo(1);
        assertThat(admin.get(page).body()).doesNotContain("2단계 인증 초기화");
        assertRedirect(lost.browser().get("/admin"), "/admin/login");
        assertRedirect(accounts.signedIn(locked).get("/admin/mfa"), "/admin/mfa/setup");

        String self = "/admin/operators/" + helper.id();
        admin.submit(self, self + "/mfa-reset", Map.of("reason", "본인"));
        assertThat(accounts.auditCount("MFA_RESET", helper.id())).isZero();
    }

    private AdminBrowser reauthenticated(Account account) {
        AdminBrowser browser = accounts.signedIn(account);
        TestAccounts.reauthenticate(browser);
        return browser;
    }

    private static Enrolled enroll(AdminBrowser browser) {
        Matcher key = MANUAL_KEY.matcher(browser.get("/admin/mfa/setup").body());
        assertThat(key.find()).isTrue();
        byte[] secret = decode(key.group(1).replace(" ", ""));
        Page done = browser.submit("/admin/mfa/setup", "/admin/mfa/setup", Map.of("code", code(secret)));
        assertThat(done.status()).isEqualTo(200);
        return new Enrolled(browser, secret,
                RECOVERY_CODE.matcher(done.body()).results().map(found -> found.group(1)).toList());
    }

    private static Page verify(AdminBrowser browser, String code) {
        return browser.submit("/admin/mfa", "/admin/mfa", Map.of("code", code));
    }

    /** 등록에 쓴 시간 칸을 기다리지 않고 지금 코드를 쓰게 한다. */
    private void allowAnyStep(Account account) {
        jdbc.sql("UPDATE operator_mfa SET last_used_step = 0 WHERE operator_id = ?")
                .param(UuidV7.toBytes(account.id())).update();
    }

    private static String code(byte[] secret) {
        return Totp.code(secret, Totp.step(Instant.now()));
    }

    private static void assertRedirect(Page page, String path) {
        assertThat(page.status()).isEqualTo(302);
        assertThat(page.location().replaceFirst("^http://[^/]+", "")).isEqualTo(path);
    }

    private static byte[] decode(String base32) {
        byte[] out = new byte[base32.length() * 5 / 8];
        int buffer = 0;
        int bits = 0;
        int at = 0;
        for (char c : base32.toCharArray()) {
            buffer = (buffer << 5) | ALPHABET.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                out[at++] = (byte) (buffer >> bits);
                buffer &= (1 << bits) - 1;
            }
        }
        return out;
    }
}
