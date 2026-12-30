package com.kharmine.core.iam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.identity.AccountProvisioningService;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.operator.OperatorAccountStore;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.id.UuidV7;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.core.support.ApiIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 권한 모델 인수 테스트: AT-06(권한 목록 부분), AT-08, AT-53 (admin TEST 1장).
 * AT-07·AT-52는 admin 모듈의 화면 요청으로 검증한다.
 *
 * <p>운영 권한의 주체는 운영자 계정이다. 서비스 회원 계정은 운영 그룹에 들어갈 수 없다(ADR 0039).
 *
 * <p>"활성 IAM 관리자 수"는 DB 전체 기준이므로, 다른 테스트가 만든 관리자가 섞이지 않게 매 테스트 앞뒤로
 * 관리자 그룹을 비운다.
 */
class IamAcceptanceIT extends ApiIntegrationTest {

    @Autowired
    com.kharmine.common.application.identity.WithdrawalService withdrawals;

    @Autowired
    IamAdminService iamAdmin;

    @Autowired
    IamStore iam;

    @Autowired
    UserAccountStore users;

    @Autowired
    AccountProvisioningService provisioning;

    @Autowired
    OperatorAccountStore operators;

    @Autowired
    JdbcClient jdbc;

    private UUID operatorsGroup;

    @BeforeEach
    @AfterEach
    void clearOperators() {
        operatorsGroup = iam.findGroupByCode(Permissions.GROUP_OPERATORS).orElseThrow().id();
        // 회원 그룹만 남긴다(다른 테스트가 만든 사용자 정의 그룹의 관리자도 수에 들어가므로).
        jdbc.sql("DELETE FROM operator_group_member").update();
    }

    /** 관리자 그룹(GROUP_OPERATORS)의 운영자. */
    private UUID operator() {
        return operatorProvisioning.ensureActiveOperator(uniqueEmail(), uniqueNickname(), PASSWORD).operatorId();
    }

    /** 어떤 그룹에도 속하지 않은 운영자(권한 없음). */
    private UUID operatorWithoutGroups() {
        UUID id = operator();
        jdbc.sql("DELETE FROM operator_group_member WHERE operator_id = ?").param(UuidV7.toBytes(id)).update();
        return id;
    }

    /** 서비스 회원. */
    private UUID member() {
        return provisioning.ensureActiveUser(uniqueEmail(), uniqueNickname(), PASSWORD).userId();
    }

    private AccountStatus operatorStatus(UUID operatorId) {
        return operators.findById(operatorId).orElseThrow().status();
    }

    @Test
    @DisplayName("AT-06(부분) 어떤 역할에도 타인 금융정보 열람 권한이 없다")
    void at06_noRoleCanReadOtherUsersFinancialData() {
        List<String> all = jdbc.sql("SELECT code FROM iam_permission").query(String.class).list();
        assertThat(all).hasSize(27);
        // 금융 자원(account·transaction·portfolio·badge·block) 권한은 전부 :own이다.
        assertThat(all)
                .filteredOn(code -> code.matches("^(account|transaction|portfolio|badge|block):.*"))
                .isNotEmpty()
                .allMatch(code -> code.endsWith(":own"));

        Set<String> adminPermissions = iam.permissionsOfGroup(operatorsGroup);
        assertThat(adminPermissions)
                .containsExactlyInAnyOrder(
                        "admin:access", "user:read", "user:suspend", "session:read:any", "session:revoke:any",
                        "community:moderate", "batch:read", "batch:run", "batch:configure", "iam:manage",
                        "audit:read")
                .noneMatch(code -> code.matches("^(account|transaction|portfolio):.*"));

        // 운영자 계정은 운영 권한만 갖는다. 금융 권한은 회원 계정(회원 그룹의 USER 역할)에만 있다.
        UUID admin = operator();
        assertThat(iam.permissionsOfOperator(admin)).contains("iam:manage")
                .noneMatch(code -> code.matches("^(account|transaction|portfolio|badge|block):.*"));
        assertThat(iam.groupCodesOfOperator(admin)).containsExactly(Permissions.GROUP_OPERATORS);
        UUID member = member();
        assertThat(iam.permissionsOf(member)).contains("account:read:own")
                .doesNotContain("admin:access", "iam:manage");
        assertThat(iam.groupCodesOf(member)).containsExactly(Permissions.GROUP_MEMBERS);
        // 운영자 ID로 회원 권한을, 회원 ID로 운영 권한을 얻을 수 없다.
        assertThat(iam.permissionsOf(admin)).isEmpty();
        assertThat(iam.permissionsOfOperator(member)).isEmpty();
    }

    @Test
    @DisplayName("AT-08 마지막 IAM 관리자 2명이 동시에 서로를 제거해도 최소 1명은 남는다")
    void at08_concurrentMutualRemovalKeepsAtLeastOneIamAdmin() throws Exception {
        for (int round = 0; round < 5; round++) {
            clearOperators();
            UUID first = operator();
            UUID second = operator();
            assertThat(iam.countActiveIamManagers()).isEqualTo(2);

            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<ErrorCode> a = pool.submit(() -> removeAfter(start, first, second));
                Future<ErrorCode> b = pool.submit(() -> removeAfter(start, second, first));
                start.countDown();
                List<ErrorCode> outcomes = new ArrayList<>();
                outcomes.add(a.get(30, TimeUnit.SECONDS));
                outcomes.add(b.get(30, TimeUnit.SECONDS));

                assertThat(iam.countActiveIamManagers()).as("round %d", round).isEqualTo(1);
                // 하나는 성공(null), 하나는 거부. 거부 사유는 순서에 따라 둘 중 하나다.
                assertThat(outcomes).containsOnlyOnce((ErrorCode) null);
                assertThat(outcomes)
                        .containsAnyOf(ErrorCode.LAST_IAM_ADMIN_REQUIRED, ErrorCode.FORBIDDEN);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private ErrorCode removeAfter(CountDownLatch start, UUID actor, UUID target) throws InterruptedException {
        start.await();
        try {
            iamAdmin.removeGroupMember(actor, operatorsGroup, target, "테스트: 동시 제거", null);
            return null;
        } catch (DomainException e) {
            return e.code();
        }
    }

    @Test
    @DisplayName("AT-08 마지막 IAM 관리자는 제거·정지할 수 없다")
    void at08_lastIamAdminCannotBeRemovedOrSuspended() {
        UUID only = operator();
        UUID other = operator();

        iamAdmin.removeGroupMember(only, operatorsGroup, other, "테스트", null);
        assertThatThrownBy(() -> iamAdmin.removeGroupMember(only, operatorsGroup, only, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.LAST_IAM_ADMIN_REQUIRED));
        assertThat(iam.permissionsOfOperator(only)).contains(Permissions.IAM_MANAGE);

        // 정지로도 0명이 되면 안 된다. 운영자 정지는 iam:manage가 필요하고 본인은 정지할 수 없으므로,
        // 관리자가 한 명뿐이면 그 관리자를 정지할 수 있는 사람이 없다.
        UUID suspender = operatorWithoutGroups();
        iamAdmin.addGroupMember(
                only, customGroupWith(Permissions.ADMIN_ACCESS, Permissions.USER_SUSPEND), suspender, "테스트", null);
        assertThatThrownBy(() -> iamAdmin.suspendOperator(suspender, only, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThatThrownBy(() -> iamAdmin.suspendOperator(only, only, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(operatorStatus(only)).isEqualTo(AccountStatus.ACTIVE);
        assertThat(iam.countActiveIamManagers()).isEqualTo(1);

        // 회원의 탈퇴는 관리자 수와 무관하다. 회원 계정은 운영 권한을 갖지 않는다(ADR 0039).
        UUID member = member();
        withdrawals.request(member, "test-" + UUID.randomUUID(), null);
        assertThat(users.findById(member).orElseThrow().status()).isEqualTo(AccountStatus.WITHDRAWAL_PENDING);
        assertThat(iam.countActiveIamManagers()).isEqualTo(1);

        // 관리자가 둘이면 한 명은 정지할 수 있다.
        iamAdmin.addGroupMember(only, operatorsGroup, other, "테스트", null);
        iamAdmin.suspendOperator(other, only, "테스트", null);
        assertThat(operatorStatus(only)).isEqualTo(AccountStatus.SUSPENDED);
        assertThat(iam.countActiveIamManagers()).isEqualTo(1);
        // 남은 한 명은 다시 보호된다. 정지된 관리자는 작업자가 될 수 없다.
        assertThatThrownBy(() -> iamAdmin.removeGroupMember(other, operatorsGroup, other, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.LAST_IAM_ADMIN_REQUIRED));
        assertThatThrownBy(() -> iamAdmin.suspendOperator(only, other, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
    }

    @Test
    @DisplayName("AT-53 본인에게 없는 권한은 줄 수 없다")
    void at53_cannotGrantPermissionsTheActorDoesNotHold() {
        UUID admin = operator();
        UUID target = operatorWithoutGroups();
        // iam:manage만 가진 사용자 정의 그룹의 구성원(운영 권한 전부를 갖지는 않는다).
        UUID limitedGroup = customGroupWith(Permissions.ADMIN_ACCESS, Permissions.IAM_MANAGE);
        UUID limitedManager = operatorWithoutGroups();
        iamAdmin.addGroupMember(admin, limitedGroup, limitedManager, "테스트: 제한된 관리자", null);
        int versionBefore = operators.findById(target).orElseThrow().authorizationVersion();

        assertThatThrownBy(() -> iamAdmin.addGroupMember(limitedManager, operatorsGroup, target, "테스트", "req-53"))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        // 자기 자신에게도 줄 수 없다.
        assertThatThrownBy(
                        () -> iamAdmin.addGroupMember(limitedManager, operatorsGroup, limitedManager, "테스트", null))
                .isInstanceOf(DomainException.class);

        assertThat(iam.permissionsOfOperator(target)).doesNotContain(Permissions.USER_SUSPEND, Permissions.ADMIN_ACCESS);
        assertThat(operators.findById(target).orElseThrow().authorizationVersion()).isEqualTo(versionBefore);
        // 거부도 감사 로그에 남는다. 작업자는 운영자다.
        assertThat(jdbc.sql("""
                                SELECT COUNT(*) FROM audit_log
                                WHERE action = 'IAM_GROUP_MEMBER_ADD' AND outcome = 'DENIED' AND target_id = ?
                                  AND actor_type = 'OPERATOR' AND actor_operator_id = ? AND actor_user_id IS NULL
                                """)
                        .params(target.toString(), UuidV7.toBytes(limitedManager))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);

        // 자신이 가진 범위 안의 권한은 줄 수 있다.
        iamAdmin.addGroupMember(limitedManager, limitedGroup, target, "테스트", null);
        assertThat(iam.permissionsOfOperator(target)).contains(Permissions.IAM_MANAGE);
        assertThat(operators.findById(target).orElseThrow().authorizationVersion()).isEqualTo(versionBefore + 1);

        // 회원 계정은 운영 그룹에 넣을 수 없다(운영자 계정이 아니므로 찾지 못한다).
        UUID member = member();
        assertThatThrownBy(() -> iamAdmin.addGroupMember(admin, limitedGroup, member, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        assertThat(iam.permissionsOf(member)).doesNotContain(Permissions.IAM_MANAGE, Permissions.ADMIN_ACCESS);
        assertThat(iam.groupCodesOf(member)).containsExactly(Permissions.GROUP_MEMBERS);
    }

    @Test
    void operatorsWithoutThePermissionAreRefusedAndReasonIsRequired() {
        UUID admin = operator();
        UUID plain = operatorWithoutGroups();
        UUID target = member();

        assertThatThrownBy(() -> iamAdmin.suspendUser(plain, target, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        // 회원 계정은 작업자가 될 수 없다.
        UUID otherMember = member();
        assertThatThrownBy(() -> iamAdmin.suspendUser(otherMember, target, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThatThrownBy(() -> iamAdmin.addGroupMember(plain, operatorsGroup, plain, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThatThrownBy(() -> iamAdmin.suspendUser(admin, target, "  ", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_REQUEST));
        assertThatThrownBy(() -> iamAdmin.suspendOperator(admin, admin, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        // 회원 그룹에는 운영자를 넣을 수 없다.
        UUID membersGroup = iam.findGroupByCode(Permissions.GROUP_MEMBERS).orElseThrow().id();
        assertThatThrownBy(() -> iamAdmin.addGroupMember(admin, membersGroup, plain, "테스트", null))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        assertThat(users.findById(target).orElseThrow().status()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void changesAreAuditedWithPermissionCodesAndNoSecrets() {
        UUID admin = operator();
        UUID target = operatorWithoutGroups();

        iamAdmin.addGroupMember(admin, operatorsGroup, target, "테스트: 운영자 추가", "req-audit");
        iamAdmin.suspendOperator(admin, target, "테스트: 정지", "req-audit");

        List<String> rows = jdbc.sql("""
                        SELECT CONCAT(action, '|', outcome, '|', reason, '|', request_id, '|',
                                      COALESCE(CAST(sanitized_before AS CHAR), ''), '|',
                                      COALESCE(CAST(sanitized_after AS CHAR), ''))
                        FROM audit_log WHERE target_id = ? AND target_type = 'OPERATOR' AND actor_type = 'OPERATOR'
                        ORDER BY action
                        """)
                .param(target.toString())
                .query(String.class)
                .list();
        // 같은 시각에 기록될 수 있어 동작 이름순으로 본다.
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0))
                .startsWith("IAM_GROUP_MEMBER_ADD|SUCCESS|테스트: 운영자 추가|req-audit|")
                .contains("iam:manage", "GROUP_OPERATORS");
        assertThat(rows.get(1)).startsWith("OPERATOR_SUSPEND|SUCCESS|").contains("ACTIVE", "SUSPENDED");
        assertThat(String.join("\n", rows)).doesNotContain("argon2").doesNotContain("@example.com");
    }

    private UUID customGroupWith(String... permissionCodes) {
        UUID roleId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        String suffix = roleId.toString().substring(0, 8);
        jdbc.sql("""
                        INSERT INTO iam_role (id, created_at, updated_at, version, code, name, built_in)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, '테스트 역할', FALSE)
                        """)
                .params(UuidV7.toBytes(roleId), "TEST_ROLE_" + suffix)
                .update();
        for (String code : permissionCodes) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_code) VALUES (?, ?)")
                    .params(UuidV7.toBytes(roleId), code)
                    .update();
        }
        jdbc.sql("""
                        INSERT INTO user_group (id, created_at, updated_at, version, code, name, built_in)
                        VALUES (?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0, ?, '테스트 그룹', FALSE)
                        """)
                .params(UuidV7.toBytes(groupId), "TEST_GROUP_" + suffix)
                .update();
        jdbc.sql("INSERT INTO group_role (group_id, role_id) VALUES (?, ?)")
                .params(UuidV7.toBytes(groupId), UuidV7.toBytes(roleId))
                .update();
        return groupId;
    }
}
