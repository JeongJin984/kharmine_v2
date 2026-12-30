package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.testsupport.KharmineMySql;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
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
 * Admin 앱 인수 테스트: AT-07, AT-52, AT-10(Admin 쪽) (admin TEST 1장). 실제 MySQL·실제 HTTP·실제 세션으로 돈다.
 * 화면이 아직 없는 경로는 "권한이 있으면 404, 없으면 403"으로 서버 판정을 확인한다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "SESSION_COOKIE_SECURE=false")
class AdminAcceptanceIT {

    private static final String PASSWORD = "correct horse battery staple";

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
    IamAdminService iamAdmin;

    @Autowired
    IamStore iam;

    @Autowired
    LoginRateLimiter loginRateLimiter;

    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void resetRateLimiter() {
        loginRateLimiter.reset();
    }

    private record Account(UUID id, String email) {
    }

    private Account account(boolean operator) {
        String email = "admin-test-" + UUID.randomUUID() + "@example.com";
        String nickname = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        // 운영자 계정과 서비스 회원 계정은 표가 다르다(ADR 0039).
        UUID id = operator
                ? operatorProvisioning.ensureActiveOperator(email, nickname, PASSWORD).operatorId()
                : provisioning.ensureActiveUser(email, nickname, PASSWORD).userId();
        return new Account(id, email);
    }

    /** 어떤 그룹에도 속하지 않은 운영자(권한 없음). */
    private Account operatorWithoutGroups() {
        Account account = account(true);
        jdbc.sql("DELETE FROM operator_group_member WHERE operator_id = ?").param(UuidV7.toBytes(account.id())).update();
        return account;
    }

    /** 기본 역할 하나만 연결한 그룹에 운영자를 넣는다(기본 그룹은 회원·관리자 둘뿐이라 테스트용 그룹을 만든다). */
    private Account accountWithRole(String roleCode) {
        Account account = operatorWithoutGroups();
        UUID groupId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO user_group (id, created_at, updated_at, version, code, name, built_in)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, '테스트 그룹', FALSE)
                        """)
                .params(UuidV7.toBytes(groupId), "TEST_" + roleCode + "_" + groupId.toString().substring(0, 8))
                .update();
        jdbc.sql("INSERT INTO group_role (group_id, role_id) SELECT ?, id FROM iam_role WHERE code = ?")
                .params(UuidV7.toBytes(groupId), roleCode)
                .update();
        jdbc.sql("INSERT INTO operator_group_member (group_id, operator_id, created_at) VALUES (?, ?, UTC_TIMESTAMP(6))")
                .params(UuidV7.toBytes(groupId), UuidV7.toBytes(account.id()))
                .update();
        return account;
    }

    private AdminBrowser signedIn(Account account) {
        AdminBrowser browser = new AdminBrowser(port);
        AdminBrowser.Page login = browser.login(account.email(), PASSWORD);
        assertThat(login.status()).isEqualTo(302);
        assertThat(login.location()).endsWith("/admin");
        return browser;
    }

    @Test
    void anonymousVisitorsAreSentToTheLoginPage() {
        AdminBrowser browser = new AdminBrowser(port);
        for (String path : List.of("/admin", "/admin/users", "/admin/groups", "/admin/jobs", "/admin/unknown")) {
            AdminBrowser.Page page = browser.get(path);
            assertThat(page.status()).as(path).isEqualTo(302);
            assertThat(page.location()).as(path).endsWith("/admin/login");
        }
        assertThat(browser.get("/admin/login").status()).isEqualTo(200);
        // 상태 확인은 공개지만 상세 정보는 없다.
        AdminBrowser.Page health = browser.get("/actuator/health");
        assertThat(health.status()).isEqualTo(200);
        assertThat(health.body()).contains("UP").doesNotContain("components");
    }

    @Test
    void loginFailureShowsTheSameMessageAndNeedsCsrf() {
        Account operator = account(true);
        AdminBrowser browser = new AdminBrowser(port);

        AdminBrowser.Page wrong = browser.login(operator.email(), "wrong password 123");
        AdminBrowser.Page unknown = browser.login("nobody-" + UUID.randomUUID() + "@example.com", PASSWORD);
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(wrong.body()).contains("이메일 또는 비밀번호가 올바르지 않습니다.").doesNotContain(operator.email());
        assertThat(unknown.body()).contains("이메일 또는 비밀번호가 올바르지 않습니다.");
        assertThat(browser.get("/admin").status()).isEqualTo(302);

        AdminBrowser.Page noCsrf =
                browser.post("/admin/login", Map.of("email", operator.email(), "password", PASSWORD), null);
        assertThat(noCsrf.status()).isEqualTo(403);
        assertThat(noCsrf.body()).contains("CSRF_INVALID");
        assertThat(browser.get("/admin").status()).isEqualTo(302);
    }

    @Test
    void operatorWithoutAdminAccessCannotOpenAdmin() {
        AdminBrowser browser = signedIn(operatorWithoutGroups());

        AdminBrowser.Page home = browser.get("/admin");
        assertThat(home.status()).isEqualTo(403);
        assertThat(home.body()).contains("이 화면을 볼 권한이 없습니다").contains("FORBIDDEN");
        assertThat(browser.get("/admin/users").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("AT-52 역할별로 남의 관리 화면은 거부되고, 메뉴 노출이 서버 판정과 일치한다")
    void at52_rolesAreLimitedToTheirOwnAreas() {
        AdminBrowser moderator = signedIn(accountWithRole("MODERATOR"));
        AdminBrowser batchOperator = signedIn(accountWithRole("BATCH_OPERATOR"));
        AdminBrowser admin = signedIn(account(true));

        // MODERATOR → 배치·IAM·감사·사용자 거부, 신고 처리는 허용.
        assertThat(moderator.get("/admin").status()).isEqualTo(200);
        assertThat(moderator.get("/admin/jobs").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/schedules").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/market-data").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/groups").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/audit-logs").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/users").status()).isEqualTo(403);
        assertThat(moderator.get("/admin/community-reports").status()).isEqualTo(200);
        assertThat(moderator.get("/admin/shared-reports").status()).isEqualTo(200);
        assertThat(postAs(moderator, "/admin/jobs").status()).isEqualTo(403);

        // BATCH_OPERATOR → IAM·모더레이션 거부, 작업 조회·실행은 허용, 스케줄 변경은 거부(batch:configure 없음).
        assertThat(batchOperator.get("/admin").status()).isEqualTo(200);
        assertThat(batchOperator.get("/admin/groups").status()).isEqualTo(403);
        assertThat(batchOperator.get("/admin/roles").status()).isEqualTo(403);
        assertThat(batchOperator.get("/admin/community-reports").status()).isEqualTo(403);
        assertThat(batchOperator.get("/admin/shared-reports").status()).isEqualTo(403);
        assertThat(postAs(batchOperator, "/admin/shared-reports/" + UUID.randomUUID() + "/hide").status()).isEqualTo(403);
        assertThat(postAs(batchOperator, "/admin/posts/" + UUID.randomUUID() + "/hide").status()).isEqualTo(403);
        assertThat(batchOperator.get("/admin/jobs").status()).isEqualTo(200);
        assertThat(batchOperator.get("/admin/jobs/new").status()).isEqualTo(200);
        // 수동 실행 접수는 허용되지만 재인증 전에는 재인증 화면으로 보낸다.
        assertThat(postAs(batchOperator, "/admin/jobs").status()).isEqualTo(302);
        assertThat(postAs(batchOperator, "/admin/schedules/" + UUID.randomUUID()).status()).isEqualTo(403);
        assertThat(postAs(batchOperator, "/admin/users/" + UUID.randomUUID() + "/suspend").status()).isEqualTo(403);

        // ADMIN은 운영 영역 전부에 들어갈 수 있다. 규칙에 없는 경로는 ADMIN도 거부된다(만능 분기 없음).
        for (String path : List.of("/admin/users", "/admin/sessions", "/admin/audit-logs", "/admin/community-reports",
                "/admin/groups", "/admin/roles", "/admin/operators", "/admin/operators/new", "/admin/jobs",
                "/admin/jobs/new", "/admin/schedules",
                "/admin/market-data", "/admin/market-data/stale", "/admin/market-data/unmapped")) {
            assertThat(admin.get(path).status()).as(path).isEqualTo(200);
        }
        assertThat(admin.get("/admin/anything-else").status()).isEqualTo(403);
        assertThat(admin.get("/admin/accounts").status()).isEqualTo(403);

        // 상단 메뉴는 서버 판정과 같은 권한으로 고른다.
        String moderatorHome = moderator.get("/admin").body();
        assertThat(moderatorHome).contains("href=\"/admin/community-reports\"")
                .doesNotContain("href=\"/admin/jobs\"", "href=\"/admin/groups\"", "href=\"/admin/users\"",
                        "href=\"/admin/audit-logs\"", "href=\"/admin/market-data\"");
        String batchHome = batchOperator.get("/admin").body();
        assertThat(batchHome).contains("href=\"/admin/jobs\"", "href=\"/admin/jobs/new\"", "href=\"/admin/schedules\"",
                        "href=\"/admin/market-data\"")
                .doesNotContain("href=\"/admin/community-reports\"", "href=\"/admin/groups\"", "href=\"/admin/users\"");
        assertThat(admin.get("/admin").body()).contains("href=\"/admin/jobs\"", "href=\"/admin/community-reports\"",
                "href=\"/admin/groups\"", "href=\"/admin/roles\"", "href=\"/admin/audit-logs\"", "href=\"/admin/users\"",
                "href=\"/admin/sessions\"", "href=\"/admin/market-data\"");
    }

    private AdminBrowser.Page postAs(AdminBrowser browser, String action) {
        return browser.submit("/admin", action, Map.of("reason", "테스트"));
    }

    @Test
    @DisplayName("AT-07 로그인 중 그룹 권한을 빼면 다음 요청부터 거부")
    void at07_removedGroupPermissionIsDeniedOnTheNextRequest() {
        Account keeper = account(true);
        Account operator = account(true);
        AdminBrowser browser = signedIn(operator);
        assertThat(browser.get("/admin").status()).isEqualTo(200);
        assertThat(browser.get("/admin/groups").status()).isEqualTo(200);

        UUID operators = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow().id();
        iamAdmin.removeGroupMember(keeper.id(), operators, operator.id(), "테스트: 권한 회수", null);

        // 다시 로그인하지 않았는데도 바로 막힌다. 세션은 살아 있다(로그인 화면으로 가지 않고 403).
        assertThat(browser.get("/admin").status()).isEqualTo(403);
        assertThat(browser.get("/admin/groups").status()).isEqualTo(403);

        // 다시 넣으면 다음 요청부터 다시 된다.
        iamAdmin.addGroupMember(keeper.id(), operators, operator.id(), "테스트: 권한 복구", null);
        assertThat(browser.get("/admin").status()).isEqualTo(200);
    }

    @Test
    @DisplayName("AT-10 정지된 운영자의 기존 세션은 다음 요청부터 거부")
    void at10_suspendedOperatorIsSignedOutOnTheNextRequest() {
        Account keeper = account(true);
        Account operator = account(true);
        AdminBrowser browser = signedIn(operator);
        assertThat(browser.get("/admin").status()).isEqualTo(200);

        iamAdmin.suspendOperator(keeper.id(), operator.id(), "테스트: 정지", null);

        AdminBrowser.Page page = browser.get("/admin");
        assertThat(page.status()).isEqualTo(302);
        assertThat(page.location()).endsWith("/admin/login");
        AdminBrowser.Page login = new AdminBrowser(port).login(operator.email(), PASSWORD);
        assertThat(login.status()).isEqualTo(401);
        assertThat(login.body()).contains("ACCOUNT_SUSPENDED");
    }

    @Test
    void logoutEndsTheSession() {
        AdminBrowser browser = signedIn(account(true));

        AdminBrowser.Page logout = browser.submit("/admin", "/admin/logout", Map.of());
        assertThat(logout.status()).isEqualTo(302);
        assertThat(logout.location()).endsWith("/admin/login");
        assertThat(browser.get("/admin").status()).isEqualTo(302);
    }

    @Test
    void reauthenticationChecksThePasswordAndOnlyReturnsInsideAdmin() {
        AdminBrowser browser = signedIn(account(true));
        String form = "/admin/reauthenticate?returnTo=/admin/groups";

        AdminBrowser.Page wrong = browser.submit(
                form, "/admin/reauthenticate", Map.of("password", "wrong password 123", "returnTo", "/admin/groups"));
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(wrong.body()).contains("INVALID_CREDENTIALS");

        AdminBrowser.Page ok = browser.submit(
                form, "/admin/reauthenticate", Map.of("password", PASSWORD, "returnTo", "/admin/groups"));
        assertThat(ok.status()).isEqualTo(302);
        assertThat(ok.location()).endsWith("/admin/groups");

        for (String evil : List.of("https://evil.example/admin/", "//evil.example/admin/", "/admin/../api/v1/me",
                "/other", "/admin\\evil", "javascript:alert(1)")) {
            AdminBrowser.Page redirected = browser.submit(
                    form, "/admin/reauthenticate", Map.of("password", PASSWORD, "returnTo", evil));
            assertThat(redirected.status()).as(evil).isEqualTo(302);
            assertThat(redirected.location()).as(evil).endsWith("/admin");
        }
    }

    @Test
    void responsesAreNotCachedAndSessionCookieIsHttpOnly() throws Exception {
        java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();
        var response = http.send(
                java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/admin/login"))
                        .build(),
                java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        String cookie = response.headers().firstValue("Set-Cookie").orElse("");
        // 운영자 세션 쿠키는 서비스 회원 세션과 이름이 다르고 /admin 밖으로 가지 않는다(ADR 0039).
        assertThat(cookie).startsWith("KHARMINE_ADMIN_SESSION=").contains("HttpOnly").contains("SameSite=Lax")
                .contains("Path=/admin");
    }

    @Test
    void templatesNeverOutputUnescapedText() throws IOException {
        Path templates = Path.of("src/main/resources/templates");
        try (Stream<Path> files = Files.walk(templates)) {
            List<Path> html = files.filter(path -> path.toString().endsWith(".html")).toList();
            assertThat(html).isNotEmpty();
            for (Path file : html) {
                String content = Files.readString(file);
                assertThat(content).as(file.toString()).doesNotContain("th:utext").doesNotContain("[(");
                assertThat(content).as(file.toString()).doesNotContainPattern("(?i)<script[^>]+src=\"https?:");
            }
        }
    }
}
