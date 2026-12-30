package com.kharmine.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.admin.support.AdminBrowser;
import com.kharmine.admin.support.TestAccounts;
import com.kharmine.admin.support.TestAccounts.Account;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
import com.kharmine.common.application.identity.LoginRateLimiter;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.testsupport.KharmineMySql;
import java.util.LinkedHashMap;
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

/** 그룹·역할 관리 화면 (admin WEB 2.2, SPEC A2): AT-53, 버전 충돌, 기본 그룹·역할 보호, 사용 중 삭제 거부. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "SESSION_COOKIE_SECURE=false")
class AdminIamIT {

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
    JdbcClient jdbc;

    @Autowired
    IamStore iam;

    TestAccounts accounts;

    @BeforeEach
    void setUp() {
        loginRateLimiter.reset();
        accounts = new TestAccounts(provisioning, operatorProvisioning, jdbc, port);
    }

    @Test
    @DisplayName("그룹·역할을 만들고 권한·멤버를 붙이면 그 사용자는 다음 요청부터 새 권한을 받는다")
    void createGroupAndRoleThenGrant() {
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);
        // 아직 어떤 그룹에도 없는 운영자. 운영 그룹의 멤버는 운영자 계정뿐이다(ADR 0039).
        Account member = accounts.operatorWithoutGroups();
        AdminBrowser memberBrowser = accounts.signedIn(member);
        assertThat(memberBrowser.get("/admin").status()).isEqualTo(403);

        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        AdminBrowser.Page createdRole = admin.submit("/admin/roles/new", "/admin/roles",
                Map.of("code", "VIEWER_" + suffix, "name", "조회 담당", "reason", "신규 조회 담당"));
        String rolePage = path(createdRole.location());
        assertThat(rolePage).startsWith("/admin/roles/");
        UUID roleId = UUID.fromString(rolePage.substring("/admin/roles/".length()));

        AdminBrowser.Page createdGroup = admin.submit("/admin/groups/new", "/admin/groups",
                Map.of("code", "VIEWERS_" + suffix, "name", "조회팀", "reason", "신규 팀"));
        String groupPage = path(createdGroup.location());
        UUID groupId = UUID.fromString(groupPage.substring("/admin/groups/".length()));

        submitWithVersion(admin, rolePage, rolePage + "/permissions", Map.of(
                "permission", Permissions.ADMIN_ACCESS, "reason", "권한 설정"), "permission", Permissions.AUDIT_READ);
        assertThat(admin.get(rolePage).body()).contains("역할 권한을 바꿨습니다.");
        submitWithVersion(admin, groupPage, groupPage + "/roles", Map.of("roleId", roleId.toString(), "reason", "역할 연결"));
        submitWithVersion(admin, groupPage, groupPage + "/members",
                Map.of("additions", member.email(), "reason", "멤버 추가"));

        assertThat(iam.permissionsOfOperator(member.id())).contains(Permissions.ADMIN_ACCESS, Permissions.AUDIT_READ);
        assertThat(memberBrowser.get("/admin").status()).isEqualTo(200);
        assertThat(memberBrowser.get("/admin/audit-logs").status()).isEqualTo(200);
        assertThat(memberBrowser.get("/admin/users").status()).isEqualTo(403);
        assertThat(accounts.auditCount("IAM_GROUP_MEMBERS_REPLACE", groupId)).isEqualTo(1);

        // 사용 중인 역할·멤버가 있는 그룹은 지울 수 없다.
        submitWithVersion(admin, rolePage, rolePage + "/delete", Map.of("reason", "정리"));
        assertThat(admin.get(rolePage).body()).contains("그룹에 연결된 역할은 지울 수 없습니다.");
        submitWithVersion(admin, groupPage, groupPage + "/delete", Map.of("reason", "정리"));
        assertThat(admin.get(groupPage).body()).contains("멤버가 있는 그룹은 지울 수 없습니다.");

        // 멤버를 빼면(체크 해제) 다음 요청부터 권한이 사라진다. 그 뒤에는 그룹·역할을 지울 수 있다.
        submitWithVersion(admin, groupPage, groupPage + "/members", Map.of("reason", "멤버 정리"));
        assertThat(memberBrowser.get("/admin").status()).isEqualTo(403);
        submitWithVersion(admin, groupPage, groupPage + "/delete", Map.of("reason", "정리"));
        assertThat(admin.get(groupPage).status()).isEqualTo(404);
        submitWithVersion(admin, rolePage, rolePage + "/delete", Map.of("reason", "정리"));
        assertThat(admin.get(rolePage).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("AT-53 화면에서도 본인에게 없는 권한은 줄 수 없다")
    void at53_cannotGrantPermissionsTheActorLacks() {
        // iam:manage는 있지만 batch:configure는 없는 운영자.
        Account limited = accounts.operatorWithoutGroups();
        UUID roleId = role("IAM_ONLY_" + suffix(), Permissions.ADMIN_ACCESS, Permissions.IAM_MANAGE);
        UUID groupId = group("IAM_TEAM_" + suffix(), roleId);
        accounts.addToGroup(limited, groupId);
        AdminBrowser browser = accounts.signedIn(limited);
        TestAccounts.reauthenticate(browser);

        UUID target = role("TARGET_" + suffix(), Permissions.ADMIN_ACCESS);
        String rolePage = "/admin/roles/" + target;
        submitWithVersion(browser, rolePage, rolePage + "/permissions",
                Map.of("permission", Permissions.ADMIN_ACCESS, "reason", "확장"), "permission", Permissions.BATCH_CONFIGURE);
        assertThat(browser.get(rolePage).body()).contains("본인에게 없는 권한은 줄 수 없습니다.", "FORBIDDEN");
        assertThat(rolePermissions(target)).doesNotContain(Permissions.BATCH_CONFIGURE);

        // 관리자 그룹(ADMIN 역할: batch:configure 포함)에 사람을 넣는 것도 거부된다.
        UUID operators = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow().id();
        Account someone = accounts.operatorWithoutGroups();
        String operatorsPage = "/admin/groups/" + operators;
        AdminBrowser.Page page = browser.get(operatorsPage);
        assertThat(page.status()).isEqualTo(200);
        // 멤버 목록 전체를 남기고 한 명만 더한다.
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("additions", someone.email());
        fields.put("reason", "추가");
        submitKeepingMembers(browser, operatorsPage, operatorsPage + "/members", fields);
        assertThat(browser.get(operatorsPage).body()).contains("본인에게 없는 권한은 줄 수 없습니다.");
        assertThat(iam.groupCodesOfOperator(someone.id())).doesNotContain(Permissions.GROUP_OPERATORS);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE outcome = 'DENIED' AND actor_type = 'OPERATOR' AND actor_operator_id = ?")
                .param(UuidV7.toBytes(limited.id())).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    @DisplayName("기본 역할·회원 그룹은 바꿀 수 없고, 낡은 버전으로 낸 폼은 VERSION_CONFLICT")
    void builtInsAreProtectedAndStaleFormsConflict() {
        AdminBrowser admin = accounts.signedIn(accounts.account(true));
        TestAccounts.reauthenticate(admin);

        UUID members = iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow().id();
        String membersPage = "/admin/groups/" + members;
        String body = admin.get(membersPage).body();
        assertThat(body).contains("회원 그룹의 USER 연결은 바꿀 수 없습니다.").doesNotContain("멤버 저장");
        admin.submit(membersPage, membersPage + "/roles", Map.of("version", "0", "reason", "x", "submitToken", UUID.randomUUID().toString()));
        assertThat(admin.get(membersPage).body()).contains("회원 그룹의 역할 연결은 바꿀 수 없습니다.");

        UUID userRole = jdbc.sql("SELECT id FROM iam_role WHERE code = 'USER'")
                .query((rs, n) -> UuidV7.fromBytes(rs.getBytes(1))).single();
        String userRolePage = "/admin/roles/" + userRole;
        String roleBody = admin.get(userRolePage).body();
        assertThat(roleBody).contains("기본 역할(읽기 전용)").doesNotContain("권한 저장");
        admin.submit(userRolePage, userRolePage + "/permissions",
                Map.of("version", version(roleBody), "permission", Permissions.IAM_MANAGE, "reason", "x"));
        assertThat(admin.get(userRolePage).body()).contains("기본 역할의 권한은 바꿀 수 없습니다.");
        assertThat(rolePermissions(userRole)).doesNotContain(Permissions.IAM_MANAGE);

        // 두 화면에서 같은 그룹을 고치면 나중 제출은 저장되지 않는다.
        UUID groupId = group("STALE_" + suffix(), null);
        String groupPage = "/admin/groups/" + groupId;
        String stale = version(admin.get(groupPage).body());
        submitWithVersion(admin, groupPage, groupPage, Map.of("name", "첫 이름", "reason", "x"));
        admin.submit(groupPage, groupPage, Map.of("version", stale, "name", "늦은 이름", "reason", "x"));
        String after = admin.get(groupPage).body();
        assertThat(after).contains("다른 사람이 먼저 바꿨습니다.", "VERSION_CONFLICT", "첫 이름").doesNotContain("value=\"늦은 이름\"");

        // 찾을 수 없는 운영자가 섞이면 아무것도 바꾸지 않는다. 회원 계정은 운영자가 아니므로 찾지 못한다(ADR 0039).
        submitWithVersion(admin, groupPage, groupPage + "/members",
                Map.of("additions", "nobody-" + UUID.randomUUID() + "@example.com", "reason", "x"));
        assertThat(admin.get(groupPage).body()).contains("찾을 수 없는 운영자가 있습니다");
        Account memberAccount = accounts.account(false);
        submitWithVersion(admin, groupPage, groupPage + "/members",
                Map.of("additions", memberAccount.email(), "reason", "x"));
        assertThat(admin.get(groupPage).body()).contains("찾을 수 없는 운영자가 있습니다");
        assertThat(iam.groupCodesOf(memberAccount.id())).containsExactly(Permissions.GROUP_MEMBERS);
    }

    // --- 도우미 ---

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    }

    private UUID role(String code, String... permissions) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO iam_role (id, created_at, updated_at, version, code, name, built_in)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, '테스트 역할', FALSE)
                        """)
                .params(UuidV7.toBytes(id), code)
                .update();
        for (String permission : permissions) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_code) VALUES (?, ?)")
                    .params(UuidV7.toBytes(id), permission).update();
        }
        return id;
    }

    private UUID group(String code, UUID roleId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO user_group (id, created_at, updated_at, version, code, name, built_in)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, '테스트 그룹', FALSE)
                        """)
                .params(UuidV7.toBytes(id), code)
                .update();
        if (roleId != null) {
            jdbc.sql("INSERT INTO group_role (group_id, role_id) VALUES (?, ?)")
                    .params(UuidV7.toBytes(id), UuidV7.toBytes(roleId)).update();
        }
        return id;
    }

    private java.util.List<String> rolePermissions(UUID roleId) {
        return jdbc.sql("SELECT permission_code FROM role_permission WHERE role_id = ?")
                .param(UuidV7.toBytes(roleId)).query(String.class).list();
    }

    private static String version(String body) {
        Matcher matcher = Pattern.compile("name=\"version\" value=\"(\\d+)\"").matcher(body);
        if (!matcher.find()) {
            throw new IllegalStateException("No version field");
        }
        return matcher.group(1);
    }

    /** 화면의 현재 버전을 넣어 낸다. {@code extra}는 같은 이름으로 한 번 더 보낼 필드(체크박스 여러 개). */
    private static void submitWithVersion(
            AdminBrowser browser, String page, String action, Map<String, String> fields, String... extra) {
        String body = browser.get(page).body();
        Map<String, String> all = new LinkedHashMap<>(fields);
        all.put("version", version(body));
        all.put("submitToken", AdminBrowser.submitToken(body));
        AdminBrowser.Page result = browser.postRaw(action, all, extra, AdminBrowser.csrf(body));
        assertThat(result.status()).as(action).isEqualTo(302);
    }

    /** 화면의 기존 멤버(keep 체크박스)를 모두 남긴 채 낸다. */
    private static void submitKeepingMembers(AdminBrowser browser, String page, String action, Map<String, String> fields) {
        String body = browser.get(page).body();
        Matcher keep = Pattern.compile("name=\"keep\" value=\"([0-9a-f-]{36})\"").matcher(body);
        java.util.List<String> extra = new java.util.ArrayList<>();
        while (keep.find()) {
            extra.add("keep");
            extra.add(keep.group(1));
        }
        Map<String, String> all = new LinkedHashMap<>(fields);
        all.put("version", version(body));
        all.put("submitToken", AdminBrowser.submitToken(body));
        assertThat(browser.postRaw(action, all, extra.toArray(String[]::new), AdminBrowser.csrf(body)).status())
                .isEqualTo(302);
    }

    private static String path(String location) {
        return location.replaceFirst("^https?://[^/]+", "");
    }
}
