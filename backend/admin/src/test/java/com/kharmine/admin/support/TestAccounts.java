package com.kharmine.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.domain.id.UuidV7;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Admin 테스트용 계정 만들기와 로그인. 비밀번호는 테스트 안에서만 쓰는 값이다. */
public final class TestAccounts {

    public static final String PASSWORD = "correct horse battery staple";

    public record Account(UUID id, String email, String nickname) {
    }

    private final AccountProvisioningService provisioning;
    private final JdbcClient jdbc;
    private final int port;

    public TestAccounts(AccountProvisioningService provisioning, JdbcClient jdbc, int port) {
        this.provisioning = provisioning;
        this.jdbc = jdbc;
        this.port = port;
    }

    /** {@code operator}면 관리자 그룹(GROUP_OPERATORS)에도 넣는다. */
    public Account account(boolean operator) {
        String email = "admin-test-" + UUID.randomUUID() + "@example.com";
        String nickname = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        return new Account(provisioning.ensureActiveUser(email, nickname, PASSWORD, operator).userId(), email, nickname);
    }

    /** 기본 역할 하나만 연결한 테스트 그룹에 넣은 사용자. */
    public Account accountWithRole(String roleCode) {
        Account account = account(false);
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
        jdbc.sql("INSERT INTO user_group_member (group_id, user_id, created_at) VALUES (?, ?, UTC_TIMESTAMP(6))")
                .params(UuidV7.toBytes(groupId), UuidV7.toBytes(account.id()))
                .update();
        return account;
    }

    public AdminBrowser signedIn(Account account) {
        AdminBrowser browser = new AdminBrowser(port);
        AdminBrowser.Page login = browser.login(account.email(), PASSWORD);
        assertThat(login.status()).isEqualTo(302);
        return browser;
    }

    /** 비밀번호를 다시 확인한다(재인증, 5분 유효). */
    public static void reauthenticate(AdminBrowser browser) {
        AdminBrowser.Page page = browser.submit("/admin/reauthenticate", "/admin/reauthenticate",
                Map.of("password", PASSWORD, "returnTo", "/admin"));
        assertThat(page.status()).isEqualTo(302);
        assertThat(page.location()).endsWith("/admin");
    }

    public int auditCount(String action, UUID targetId) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_log WHERE action = ? AND target_id = ?")
                .params(action, targetId.toString())
                .query(Integer.class)
                .single();
    }

    public String accountStatus(UUID userId) {
        return jdbc.sql("SELECT account_status FROM app_user WHERE id = ?")
                .param(UuidV7.toBytes(userId))
                .query(String.class)
                .single();
    }
}
