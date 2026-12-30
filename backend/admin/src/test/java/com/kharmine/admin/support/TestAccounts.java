package com.kharmine.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.operator.OperatorProvisioningService;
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
    private final OperatorProvisioningService operatorProvisioning;
    private final JdbcClient jdbc;
    private final int port;

    public TestAccounts(
            AccountProvisioningService provisioning, OperatorProvisioningService operatorProvisioning, JdbcClient jdbc,
            int port) {
        this.provisioning = provisioning;
        this.operatorProvisioning = operatorProvisioning;
        this.jdbc = jdbc;
        this.port = port;
    }

    /**
     * {@code operator}면 관리자 그룹(GROUP_OPERATORS)의 운영자 계정, 아니면 서비스 회원 계정이다(ADR 0039).
     * 회원 계정은 관리자 페이지에 로그인할 수 없다.
     */
    public Account account(boolean operator) {
        String email = "admin-test-" + UUID.randomUUID() + "@example.com";
        String nickname = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        UUID id = operator
                ? operatorProvisioning.ensureActiveOperator(email, nickname, PASSWORD).operatorId()
                : provisioning.ensureActiveUser(email, nickname, PASSWORD).userId();
        return new Account(id, email, nickname);
    }

    /** 어떤 그룹에도 속하지 않은 활성 운영자(권한 없음). */
    public Account operatorWithoutGroups() {
        Account account = account(true);
        jdbc.sql("DELETE FROM operator_group_member WHERE operator_id = ?").param(UuidV7.toBytes(account.id())).update();
        return account;
    }

    /** 기본 역할 하나만 연결한 테스트 그룹에 넣은 운영자. */
    public Account accountWithRole(String roleCode) {
        Account account = operatorWithoutGroups();
        addToGroup(account, newGroupWithRole(roleCode));
        return account;
    }

    public UUID newGroupWithRole(String roleCode) {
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
        return groupId;
    }

    public void addToGroup(Account operator, UUID groupId) {
        jdbc.sql("INSERT INTO operator_group_member (group_id, operator_id, created_at) VALUES (?, ?, UTC_TIMESTAMP(6))")
                .params(UuidV7.toBytes(groupId), UuidV7.toBytes(operator.id()))
                .update();
    }

    /**
     * 서비스 회원의 로그인 세션을 흉내 낸다(실제 세션 행 + 관리 정보). 회원은 관리자 페이지에 로그인할 수 없어
     * 이 모듈에서는 직접 넣는다. 돌려주는 값은 실제 세션 ID다.
     */
    public String memberSession(Account member) {
        String sessionId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        jdbc.sql("""
                        INSERT INTO SPRING_SESSION (PRIMARY_ID, SESSION_ID, CREATION_TIME, LAST_ACCESS_TIME,
                            MAX_INACTIVE_INTERVAL, EXPIRY_TIME, PRINCIPAL_NAME)
                        VALUES (?, ?, ?, ?, 1800, ?, ?)
                        """)
                .params(UUID.randomUUID().toString(), sessionId, now, now, now + 1_800_000L, member.id().toString())
                .update();
        jdbc.sql("""
                        INSERT INTO user_session_activity (management_id, framework_session_ref, user_id,
                            authenticated_at, last_seen_at, absolute_expires_at, masked_ip, user_agent_summary)
                        VALUES (?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6) + INTERVAL 12 HOUR,
                            '127.0.0.*', 'Chrome')
                        """)
                .params(UuidV7.toBytes(UUID.randomUUID()), sessionId, UuidV7.toBytes(member.id()))
                .update();
        return sessionId;
    }

    public boolean sessionExists(String sessionId) {
        return jdbc.sql("SELECT COUNT(*) FROM SPRING_SESSION WHERE SESSION_ID = ?").param(sessionId)
                .query(Integer.class).single() == 1;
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

    public String operatorStatus(UUID operatorId) {
        return jdbc.sql("SELECT account_status FROM operator_account WHERE id = ?")
                .param(UuidV7.toBytes(operatorId))
                .query(String.class)
                .single();
    }

    public String accountStatus(UUID userId) {
        return jdbc.sql("SELECT account_status FROM app_user WHERE id = ?")
                .param(UuidV7.toBytes(userId))
                .query(String.class)
                .single();
    }
}
