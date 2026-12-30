package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.admin.support.TestAccounts;
import com.kharmine.admin.support.TestAccounts.Account;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.identity.PasswordResetService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.testsupport.KharmineMySql;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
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

/**
 * 계정은 운영자가 만들고 사용자는 일회용 링크로 비밀번호를 정한다 (AUTH-01·02·04, admin SPEC A3, ADR 0036).
 * 실제 MySQL·실제 HTTP·실제 세션 저장소로 돈다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"SESSION_COOKIE_SECURE=false", "APP_PUBLIC_ORIGIN=https://kharmine.test"})
class AdminAccountCreationIT {

    private static final Pattern LINK =
            Pattern.compile("data-testid=\"password-link\">(https://kharmine\\.test/password-reset#token=([^<]+))<");
    private static final String NEW_PASSWORD = "a brand new passphrase";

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
    PasswordResetService passwords;

    @Autowired
    com.kharmine.common.application.identity.AuthenticationService authentication;

    @Autowired
    LoginRateLimiter loginRateLimiter;

    @Autowired
    JdbcClient jdbc;

    TestAccounts accounts;

    @BeforeEach
    void setUp() {
        loginRateLimiter.reset();
        accounts = new TestAccounts(provisioning, operatorProvisioning, jdbc, port);
    }

    @Test
    @DisplayName("AT-119 운영자가 계정을 만들면 링크가 한 번 나오고, 그 링크로 비밀번호를 정하면 계정이 활성화된다")
    void createAccountThenSetPasswordWithTheLink() {
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);
        String email = newEmail();
        String nickname = newNickname();

        AdminBrowser.Page created = admin.submit("/admin/users/new", "/admin/users",
                Map.of("email", email, "nickname", nickname, "reason", "신규 사용자"));

        // 리다이렉트하지 않고 바로 그린다. 링크가 세션(DB)에 남지 않는다.
        assertThat(created.status()).isEqualTo(200);
        String token = tokenOn(created);
        UUID userId = userId(email);
        assertThat(accounts.accountStatus(userId)).isEqualTo("PENDING_VERIFICATION");
        assertThat(accounts.auditCount("USER_CREATE", userId)).isEqualTo(1);
        assertThat(storedAnywhere(token)).as("링크의 토큰 원문은 어디에도 저장되지 않는다").isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE target_id = ? AND (reason LIKE ? OR "
                + "CAST(sanitized_after AS CHAR) LIKE ?)", userId.toString(), "%" + email + "%", "%" + email + "%"))
                .as("감사 로그에 이메일을 남기지 않는다").isZero();

        // 비밀번호를 정하기 전에는 로그인할 수 없다.
        assertThat(new AdminBrowser(port).login(email, NEW_PASSWORD).status()).isEqualTo(401);

        passwords.reset(token, NEW_PASSWORD);
        assertThat(accounts.accountStatus(userId)).isEqualTo("ACTIVE");
        // 서비스에는 로그인되지만, 회원 계정이라 관리자 페이지에는 로그인할 수 없다(ADR 0039).
        assertThat(authentication.login(email, NEW_PASSWORD, "127.0.0.1").id()).isEqualTo(userId);
        assertThat(new AdminBrowser(port).login(email, NEW_PASSWORD).status()).isEqualTo(401);

        // 링크는 한 번만 쓸 수 있다.
        assertThatThrownBy(() -> passwords.reset(token, "another passphrase 1"))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
    }

    @Test
    @DisplayName("AT-119 이미 있는 이메일·닉네임으로는 만들 수 없고, 같은 폼을 다시 내도 두 번 만들지 않는다")
    void duplicatesAreRejectedAndAResubmittedFormIsNotRunAgain() {
        Account existing = accounts.account(false);
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);

        AdminBrowser.Page sameEmail = admin.submit("/admin/users/new", "/admin/users",
                Map.of("email", existing.email(), "nickname", newNickname(), "reason", "중복 확인"));
        assertThat(sameEmail.status()).isEqualTo(302);
        assertThat(admin.get("/admin/users/new").body()).contains("이미 등록된 이메일입니다.");

        AdminBrowser.Page sameNickname = admin.submit("/admin/users/new", "/admin/users",
                Map.of("email", newEmail(), "nickname", existing.nickname(), "reason", "중복 확인"));
        assertThat(sameNickname.status()).isEqualTo(302);
        assertThat(admin.get("/admin/users/new").body()).contains("이미 사용 중인 닉네임입니다.");

        AdminBrowser.Page noReason = admin.submit("/admin/users/new", "/admin/users",
                Map.of("email", newEmail(), "nickname", newNickname(), "reason", " "));
        assertThat(noReason.status()).isEqualTo(302);
        assertThat(admin.get("/admin/users/new").body()).contains("사유를 입력해 주세요.");

        String form = admin.get("/admin/users/new").body();
        String email = newEmail();
        Map<String, String> fields = Map.of(
                "email", email, "nickname", newNickname(), "reason", "신규 사용자",
                "submitToken", AdminBrowser.submitToken(form));
        assertThat(admin.post("/admin/users", fields, AdminBrowser.csrf(form)).status()).isEqualTo(200);
        AdminBrowser.Page again = admin.post("/admin/users", fields, AdminBrowser.csrf(form));
        assertThat(again.status()).isEqualTo(302);
        assertThat(count("SELECT COUNT(*) FROM app_user WHERE email_normalized = ?", email)).isEqualTo(1);
        assertThat(accounts.auditCount("USER_CREATE", userId(email))).isEqualTo(1);
    }

    @Test
    @DisplayName("AT-119·120 계정 만들기와 링크 내기는 iam:manage와 재인증이 필요하다")
    void needsIamManageAndRecentReauthentication() {
        Account target = accounts.account(false);

        // 사용자 화면만 볼 수 있는 운영자.
        AdminBrowser reader = accounts.signedIn(accounts.accountWithRole("MODERATOR"));
        assertThat(reader.get("/admin/users/new").status()).isEqualTo(403);
        assertThat(reader.post("/admin/users", Map.of("email", newEmail(), "nickname", newNickname(),
                "reason", "권한 없음"), AdminBrowser.csrf(reader.get("/admin").body())).status()).isEqualTo(403);
        assertThat(reader.post("/admin/users/" + target.id() + "/password-link", Map.of("reason", "권한 없음"),
                AdminBrowser.csrf(reader.get("/admin").body())).status()).isEqualTo(403);

        // 관리자라도 방금 비밀번호를 다시 확인하지 않았으면 처리하지 않는다.
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        String email = newEmail();
        AdminBrowser.Page page = admin.submit("/admin/users/new", "/admin/users",
                Map.of("email", email, "nickname", newNickname(), "reason", "신규 사용자"));
        assertThat(page.status()).isEqualTo(302);
        assertThat(page.location()).contains("/admin/reauthenticate");
        assertThat(count("SELECT COUNT(*) FROM app_user WHERE email_normalized = ?", email)).isZero();
    }

    @Test
    @DisplayName("AT-120 비밀번호를 잊었으면 운영자가 새 링크를 낸다. 앞서 낸 링크는 못 쓰고, 새 비밀번호를 정하면 세션이 끊긴다")
    void aNewLinkReplacesTheOldOneAndEndsSessions() {
        Account target = accounts.account(false);
        String targetSession = accounts.memberSession(target);
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);
        String detail = "/admin/users/" + target.id();
        assertThat(admin.get(detail).body()).contains("비밀번호 설정 링크");

        String first = tokenOn(admin.submit(detail, detail + "/password-link", Map.of("reason", "비밀번호 분실")));
        String second = tokenOn(admin.submit(detail, detail + "/password-link", Map.of("reason", "링크 분실")));
        assertThat(second).isNotEqualTo(first);
        assertThat(accounts.auditCount("USER_PASSWORD_LINK_ISSUE", target.id())).isEqualTo(2);

        assertThatThrownBy(() -> passwords.reset(first, NEW_PASSWORD))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TOKEN_INVALID));
        passwords.reset(second, NEW_PASSWORD);

        // 기존 세션은 끊기고, 옛 비밀번호로는 로그인되지 않는다.
        assertThat(accounts.sessionExists(targetSession)).isFalse();
        assertThatThrownBy(() -> authentication.login(target.email(), TestAccounts.PASSWORD, "127.0.0.1"))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_CREDENTIALS));
        assertThat(authentication.login(target.email(), NEW_PASSWORD, "127.0.0.1").id()).isEqualTo(target.id());
        // 회원 계정으로는 관리자 페이지에 로그인할 수 없다(ADR 0039).
        assertThat(new AdminBrowser(port).login(target.email(), NEW_PASSWORD).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("AT-120 정지된 계정에는 링크를 낼 수 없다")
    void noLinkForASuspendedAccount() {
        Account target = accounts.account(false);
        jdbc.sql("UPDATE app_user SET account_status = 'SUSPENDED' WHERE id = ?")
                .param(UuidV7.toBytes(target.id()))
                .update();
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);
        String detail = "/admin/users/" + target.id();

        assertThat(admin.get(detail).body()).doesNotContain("/password-link");
        String users = admin.get("/admin/users/new").body();
        AdminBrowser.Page refused = admin.post(detail + "/password-link",
                Map.of("reason", "확인", "submitToken", AdminBrowser.submitToken(users)), AdminBrowser.csrf(users));
        assertThat(refused.status()).isEqualTo(302);
        assertThat(accounts.auditCount("USER_PASSWORD_LINK_ISSUE", target.id())).isZero();
    }

    @Test
    @DisplayName("AT-121 최초 관리자는 관리자가 한 명도 없을 때만 만들 수 있다")
    void theFirstOperatorCanOnlyBeInvitedWhileThereIsNoAdministrator() {
        accounts.account(true);

        assertThatThrownBy(() -> operatorProvisioning.inviteFirstOperator(newEmail(), newNickname()))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    private static String tokenOn(AdminBrowser.Page page) {
        assertThat(page.status()).isEqualTo(200);
        Matcher link = LINK.matcher(page.body());
        assertThat(link.find()).as("비밀번호 설정 링크가 화면에 있다").isTrue();
        return URLDecoder.decode(link.group(2), StandardCharsets.UTF_8);
    }

    private UUID userId(String email) {
        return UuidV7.fromBytes(jdbc.sql("SELECT id FROM app_user WHERE email_normalized = ?")
                .param(email)
                .query(byte[].class)
                .single());
    }

    /** 토큰 원문이 DB에 평문으로 들어간 곳의 수(토큰 표의 해시 열, 세션 속성). */
    private int storedAnywhere(String token) {
        return count("SELECT COUNT(*) FROM verification_token WHERE token_hash = ?", token)
                + count("SELECT COUNT(*) FROM SPRING_SESSION_ATTRIBUTES WHERE LOCATE(?, ATTRIBUTE_BYTES) > 0", token);
    }

    private int count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }

    private static String newEmail() {
        return "created-" + UUID.randomUUID() + "@example.com";
    }

    private static String newNickname() {
        return "c" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
    }
}
