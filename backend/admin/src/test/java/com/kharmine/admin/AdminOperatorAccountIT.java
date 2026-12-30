package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.admin.support.TestAccounts;
import com.kharmine.admin.support.TestAccounts.Account;
import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.AuthenticationService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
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
 * 운영자 계정은 서비스 회원 계정과 표·로그인·세션이 따로다 (admin SPEC A9, ADR 0039).
 * 실제 MySQL·실제 HTTP·실제 세션 저장소로 돈다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"SESSION_COOKIE_SECURE=false", "APP_PUBLIC_ORIGIN=https://kharmine.test"})
class AdminOperatorAccountIT {

    private static final Pattern LINK =
            Pattern.compile("data-testid=\"password-link\">(https://kharmine\\.test/admin/password#token=([^<]+))<");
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
    AuthenticationService memberAuthentication;

    @Autowired
    IamAdminService iamAdmin;

    @Autowired
    IamStore iam;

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
    @DisplayName("AT-123 회원 계정은 관리자 페이지에, 운영자 계정은 서비스에 로그인할 수 없다")
    void at123_memberAndOperatorAccountsDoNotCross() {
        Account member = accounts.account(false);
        Account operator = accounts.account(true);

        // 회원 계정: 비밀번호가 맞아도 관리자 페이지 로그인은 같은 실패 문구로 거부된다.
        AdminBrowser browser = new AdminBrowser(port);
        AdminBrowser.Page refused = browser.login(member.email(), TestAccounts.PASSWORD);
        assertThat(refused.status()).isEqualTo(401);
        assertThat(refused.body()).contains("이메일 또는 비밀번호가 올바르지 않습니다.");
        assertThat(browser.get("/admin").status()).isEqualTo(302);

        // 운영자 계정: 서비스 로그인 유스케이스는 운영자 표를 보지 않는다.
        assertThatThrownBy(() -> memberAuthentication.login(operator.email(), TestAccounts.PASSWORD, "127.0.0.1"))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_CREDENTIALS));
        assertThat(count("SELECT COUNT(*) FROM app_user WHERE email_normalized = ?", operator.email())).isZero();
        assertThat(accounts.signedIn(operator).get("/admin").status()).isEqualTo(200);

        // 같은 이메일의 회원 계정이 따로 있어도 서로 다른 계정이다. 회원 쪽 비밀번호로는 관리자 페이지에 못 들어온다.
        String memberPassword = "member only passphrase 1";
        UUID sameEmailMember =
                provisioning.ensureActiveUser(operator.email(), "m" + operator.nickname().substring(1), memberPassword)
                        .userId();
        assertThat(sameEmailMember).isNotEqualTo(operator.id());
        assertThat(new AdminBrowser(port).login(operator.email(), memberPassword).status()).isEqualTo(401);
        assertThat(memberAuthentication.login(operator.email(), memberPassword, "127.0.0.1").id())
                .isEqualTo(sameEmailMember);
        // 회원에게는 운영 권한이 없다.
        assertThat(iam.permissionsOf(sameEmailMember)).doesNotContain(Permissions.ADMIN_ACCESS);
    }

    @Test
    @DisplayName("AT-124 관리자가 운영자 계정을 만들면 링크가 한 번 나오고, 비밀번호를 정한 뒤 그룹에 넣어야 화면이 열린다")
    void at124_createOperatorSetPasswordThenGrant() {
        Account adminAccount = accounts.account(true);
        AdminBrowser admin = accounts.signedIn(adminAccount);
        String email = "new-op-" + UUID.randomUUID() + "@example.com";

        // 재인증 전에는 만들지 않는다.
        AdminBrowser.Page early = admin.submit("/admin/operators/new", "/admin/operators",
                Map.of("email", email, "name", "새 운영자", "reason", "신규 운영자"));
        assertThat(early.status()).isEqualTo(302);
        assertThat(early.location()).contains("/admin/reauthenticate");
        assertThat(count("SELECT COUNT(*) FROM operator_account WHERE email_normalized = ?", email)).isZero();

        TestAccounts.reauthenticate(admin);
        AdminBrowser.Page created = admin.submit("/admin/operators/new", "/admin/operators",
                Map.of("email", email, "name", "새 운영자", "reason", "신규 운영자"));
        assertThat(created.status()).isEqualTo(200);
        String token = tokenOn(created);
        UUID operatorId = UuidV7.fromBytes(jdbc.sql("SELECT id FROM operator_account WHERE email_normalized = ?")
                .param(email).query(byte[].class).single());
        assertThat(accounts.operatorStatus(operatorId)).isEqualTo("PENDING_VERIFICATION");
        assertThat(count("SELECT COUNT(*) FROM app_user WHERE email_normalized = ?", email))
                .as("회원 계정은 생기지 않는다").isZero();
        assertThat(count("""
                SELECT COUNT(*) FROM audit_log WHERE action = 'OPERATOR_CREATE' AND target_type = 'OPERATOR'
                AND target_id = ? AND actor_type = 'OPERATOR' AND actor_operator_id = ? AND actor_user_id IS NULL
                """, operatorId.toString(), UuidV7.toBytes(adminAccount.id()))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM operator_password_token WHERE token_hash = ?", token)
                + count("SELECT COUNT(*) FROM SPRING_SESSION_ATTRIBUTES WHERE LOCATE(?, ATTRIBUTE_BYTES) > 0", token))
                .as("링크의 토큰 원문은 어디에도 저장되지 않는다").isZero();
        assertThat(admin.get("/admin/operators").body()).contains(email, "비밀번호 설정 전");

        // 비밀번호를 정하기 전에는 로그인할 수 없다.
        assertThat(new AdminBrowser(port).login(email, NEW_PASSWORD).status()).isEqualTo(401);

        // 새 운영자가 링크 화면에서 비밀번호를 정한다(로그인 없이 열린다).
        AdminBrowser fresh = new AdminBrowser(port);
        assertThat(fresh.get("/admin/password").status()).isEqualTo(200);
        AdminBrowser.Page mismatch = fresh.submit("/admin/password", "/admin/password",
                Map.of("token", token, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD + "x"));
        assertThat(mismatch.status()).isEqualTo(422);
        AdminBrowser.Page set = fresh.submit("/admin/password", "/admin/password",
                Map.of("token", token, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD));
        assertThat(set.status()).isEqualTo(302);
        assertThat(set.location()).endsWith("/admin/login");
        assertThat(accounts.operatorStatus(operatorId)).isEqualTo("ACTIVE");

        // 링크는 한 번만 쓸 수 있다.
        AdminBrowser.Page reused = new AdminBrowser(port).submit("/admin/password", "/admin/password",
                Map.of("token", token, "newPassword", "another passphrase 99", "confirmPassword", "another passphrase 99"));
        assertThat(reused.status()).isEqualTo(422);
        assertThat(reused.body()).contains("TOKEN_INVALID");

        // 그룹에 넣기 전에는 권한이 없다. 로그인은 되지만 어떤 화면도 열리지 않는다.
        AdminBrowser operator = new AdminBrowser(port);
        assertThat(operator.login(email, NEW_PASSWORD).status()).isEqualTo(302);
        assertThat(operator.get("/admin").status()).isEqualTo(403);

        UUID operators = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow().id();
        iamAdmin.addGroupMember(adminAccount.id(), operators, operatorId, "테스트: 관리자 지정", null);
        assertThat(operator.get("/admin").status()).isEqualTo(200);
        assertThat(operator.get("/admin/operators/" + operatorId).body()).contains(email, "GROUP_OPERATORS");

        // 회원 그룹에는 운영자를 넣을 수 없다.
        UUID members = iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow().id();
        assertThatThrownBy(() -> iamAdmin.addGroupMember(adminAccount.id(), members, operatorId, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    @Test
    @DisplayName("AT-124 운영자 화면은 iam:manage가 필요하고, 같은 이메일로 두 번 만들 수 없다")
    void at124_operatorScreensNeedIamManage() {
        AdminBrowser moderator = accounts.signedIn(accounts.accountWithRole("MODERATOR"));
        assertThat(moderator.get("/admin/operators").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/operators/new").status()).isEqualTo(403);
        assertThat(moderator.post("/admin/operators", Map.of("email", "x@example.com", "name", "x", "reason", "권한 없음"),
                AdminBrowser.csrf(moderator.get("/admin").body())).status()).isEqualTo(403);

        Account existing = accounts.account(true);
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);
        AdminBrowser.Page duplicate = admin.submit("/admin/operators/new", "/admin/operators",
                Map.of("email", existing.email(), "name", "중복", "reason", "중복 시도"));
        assertThat(duplicate.status()).isEqualTo(302);
        assertThat(admin.get("/admin/operators/new").body()).contains("이미 등록된 운영자 이메일입니다.");
        assertThat(count("SELECT COUNT(*) FROM operator_account WHERE email_normalized = ?", existing.email()))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AT-125 마지막 관리자는 정지하거나 그룹에서 뺄 수 없고, 운영자를 정지하면 그 운영자의 세션이 끊긴다")
    void at125_lastIamManagerIsProtectedAndSuspensionEndsSessions() {
        // 다른 테스트가 만든 관리자를 모두 치워 관리자가 둘뿐인 상태로 만든다.
        UUID operators = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow().id();
        Account keeper = accounts.account(true);
        Account other = accounts.account(true);
        jdbc.sql("""
                        DELETE m FROM operator_group_member m
                        JOIN group_role gr ON gr.group_id = m.group_id
                        JOIN role_permission rp ON rp.role_id = gr.role_id AND rp.permission_code = 'iam:manage'
                        WHERE m.operator_id NOT IN (?, ?)
                        """)
                .params(UuidV7.toBytes(keeper.id()), UuidV7.toBytes(other.id()))
                .update();
        assertThat(iam.countActiveIamManagers()).isEqualTo(2);

        // 운영자를 정지하면 기존 세션이 끊기고 다시 로그인할 수 없다.
        AdminBrowser otherSession = accounts.signedIn(other);
        assertThat(otherSession.get("/admin").status()).isEqualTo(200);
        AdminBrowser admin = accounts.signedIn(keeper);
        TestAccounts.reauthenticate(admin);
        String otherPage = "/admin/operators/" + other.id();
        admin.submit(otherPage, otherPage + "/suspend", Map.of("reason", "퇴사"));
        assertThat(accounts.operatorStatus(other.id())).isEqualTo("SUSPENDED");
        assertThat(count("SELECT COUNT(*) FROM operator_session_activity WHERE operator_id = ?",
                (Object) UuidV7.toBytes(other.id()))).isZero();
        AdminBrowser.Page after = otherSession.get("/admin");
        assertThat(after.status()).isEqualTo(302);
        assertThat(after.location()).endsWith("/admin/login");
        assertThat(new AdminBrowser(port).login(other.email(), TestAccounts.PASSWORD).body())
                .contains("ACCOUNT_SUSPENDED");
        assertThat(accounts.auditCount("OPERATOR_SUSPEND", other.id())).isEqualTo(1);

        // 이제 keeper가 마지막 관리자다. 정지도, 그룹에서 빼는 것도 거부된다.
        assertThat(iam.countActiveIamManagers()).isEqualTo(1);
        assertThatThrownBy(() -> iamAdmin.removeGroupMember(keeper.id(), operators, keeper.id(), "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.LAST_IAM_ADMIN_REQUIRED));
        assertThatThrownBy(() -> iamAdmin.suspendOperator(keeper.id(), keeper.id(), "테스트", null))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(iam.groupCodesOfOperator(keeper.id())).contains(Permissions.GROUP_OPERATORS);
        assertThat(accounts.operatorStatus(keeper.id())).isEqualTo("ACTIVE");

        // 정지를 풀면 둘이 되고, 그때는 한 명을 정지할 수 있다. 남은 한 명은 다시 보호된다.
        admin.submit(otherPage, otherPage + "/unsuspend", Map.of("reason", "복귀"));
        assertThat(accounts.operatorStatus(other.id())).isEqualTo("ACTIVE");
        iamAdmin.suspendOperator(other.id(), keeper.id(), "테스트: 교대", null);
        assertThatThrownBy(() -> iamAdmin.removeGroupMember(other.id(), operators, other.id(), "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.LAST_IAM_ADMIN_REQUIRED));
        // 회원 계정은 운영자 작업의 작업자가 될 수 없다.
        Account member = accounts.account(false);
        assertThatThrownBy(() -> iamAdmin.unsuspendOperator(member.id(), keeper.id(), "테스트", null))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        iamAdmin.unsuspendOperator(other.id(), keeper.id(), "테스트: 복구", null);
    }

    private static String tokenOn(AdminBrowser.Page page) {
        assertThat(page.status()).isEqualTo(200);
        Matcher link = LINK.matcher(page.body());
        assertThat(link.find()).as("운영자 비밀번호 설정 링크가 화면에 있다").isTrue();
        return URLDecoder.decode(link.group(2), StandardCharsets.UTF_8);
    }

    private int count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }
}
