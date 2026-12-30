package com.kharmine.common.persistence.iam;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.iam.IamAdminStore;
import com.kharmine.common.domain.identity.EmailMasking;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcIamAdminStore implements IamAdminStore {

    private static final String GROUP_COLUMNS = """
            SELECT g.id, g.code, g.name, g.description, g.built_in, g.version,
                   (SELECT GROUP_CONCAT(r.code ORDER BY r.code SEPARATOR ',')
                      FROM group_role gr JOIN iam_role r ON r.id = gr.role_id WHERE gr.group_id = g.id) AS role_codes,
                   (SELECT COUNT(*) FROM user_group_member m WHERE m.group_id = g.id)
                     + (SELECT COUNT(*) FROM operator_group_member om WHERE om.group_id = g.id) AS member_count
            FROM user_group g
            """;

    private static final String ROLE_COLUMNS = """
            SELECT r.id, r.code, r.name, r.built_in, r.version,
                   (SELECT GROUP_CONCAT(rp.permission_code ORDER BY rp.permission_code SEPARATOR ',')
                      FROM role_permission rp WHERE rp.role_id = r.id) AS permissions,
                   (SELECT COUNT(*) FROM group_role gr WHERE gr.role_id = r.id) AS group_count
            FROM iam_role r
            """;

    private final JdbcClient jdbc;

    JdbcIamAdminStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Group> groups() {
        return jdbc.sql(GROUP_COLUMNS + " ORDER BY g.built_in DESC, g.code").query(JdbcIamAdminStore::group).list();
    }

    @Override
    public Optional<Group> group(UUID groupId) {
        return jdbc.sql(GROUP_COLUMNS + " WHERE g.id = ?").param(bytes(groupId)).query(JdbcIamAdminStore::group).optional();
    }

    @Override
    public Optional<Group> lockGroup(UUID groupId) {
        boolean exists = jdbc.sql("SELECT id FROM user_group WHERE id = ? FOR UPDATE")
                .param(bytes(groupId)).query(byte[].class).optional().isPresent();
        return exists ? group(groupId) : Optional.empty();
    }

    private static Group group(ResultSet rs, int rowNum) throws SQLException {
        return new Group(
                uuid(rs, "id"), rs.getString("code"), rs.getString("name"), rs.getString("description"),
                rs.getBoolean("built_in"), rs.getInt("version"), split(rs.getString("role_codes")),
                rs.getInt("member_count"));
    }

    @Override
    public Set<UUID> roleIdsOfGroup(UUID groupId) {
        return new HashSet<>(jdbc.sql("SELECT role_id FROM group_role WHERE group_id = ?")
                .param(bytes(groupId))
                .query((rs, n) -> uuid(rs, "role_id"))
                .list());
    }

    @Override
    public List<Member> members(UUID groupId, int limit) {
        return jdbc.sql("""
                        SELECT x.id, x.nickname, x.email, x.account_status, x.is_operator FROM (
                            SELECT u.id, p.nickname, u.email, u.account_status, FALSE AS is_operator
                            FROM user_group_member m
                            JOIN app_user u ON u.id = m.user_id
                            JOIN public_profile p ON p.user_id = u.id
                            WHERE m.group_id = ?
                            UNION ALL
                            SELECT o.id, o.name, o.email, o.account_status, TRUE
                            FROM operator_group_member om
                            JOIN operator_account o ON o.id = om.operator_id
                            WHERE om.group_id = ?
                        ) AS x
                        ORDER BY x.nickname, x.id
                        LIMIT ?
                        """)
                .params(bytes(groupId), bytes(groupId), limit)
                .query((rs, n) -> new Member(
                        uuid(rs, "id"), rs.getString("nickname"),
                        rs.getBoolean("is_operator") ? rs.getString("email") : EmailMasking.mask(rs.getString("email")),
                        rs.getString("account_status")))
                .list();
    }

    @Override
    public Set<UUID> memberIds(UUID groupId) {
        return new HashSet<>(jdbc.sql("SELECT operator_id FROM operator_group_member WHERE group_id = ?")
                .param(bytes(groupId))
                .query((rs, n) -> uuid(rs, "operator_id"))
                .list());
    }

    @Override
    public List<Role> roles() {
        return jdbc.sql(ROLE_COLUMNS + " ORDER BY r.built_in DESC, r.code").query(JdbcIamAdminStore::role).list();
    }

    @Override
    public Optional<Role> role(UUID roleId) {
        return jdbc.sql(ROLE_COLUMNS + " WHERE r.id = ?").param(bytes(roleId)).query(JdbcIamAdminStore::role).optional();
    }

    @Override
    public Optional<Role> lockRole(UUID roleId) {
        boolean exists = jdbc.sql("SELECT id FROM iam_role WHERE id = ? FOR UPDATE")
                .param(bytes(roleId)).query(byte[].class).optional().isPresent();
        return exists ? role(roleId) : Optional.empty();
    }

    private static Role role(ResultSet rs, int rowNum) throws SQLException {
        return new Role(
                uuid(rs, "id"), rs.getString("code"), rs.getString("name"), rs.getBoolean("built_in"),
                rs.getInt("version"), split(rs.getString("permissions")), rs.getInt("group_count"));
    }

    @Override
    public Set<String> permissionsOfRoles(Set<UUID> roleIds) {
        if (roleIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("SELECT DISTINCT permission_code FROM role_permission WHERE role_id IN (:ids)")
                .param("ids", roleIds.stream().map(id -> bytes(id)).toList())
                .query(String.class)
                .list());
    }

    @Override
    public List<Permission> permissions() {
        return jdbc.sql("SELECT code, description FROM iam_permission ORDER BY code")
                .query((rs, n) -> new Permission(rs.getString("code"), rs.getString("description")))
                .list();
    }

    @Override
    public Optional<UUID> operatorIdByEmailNormalized(String emailNormalized) {
        return jdbc.sql("SELECT id FROM operator_account WHERE email_normalized = ?")
                .param(emailNormalized).query((rs, n) -> uuid(rs, "id")).optional();
    }

    @Override
    public boolean insertGroup(UUID id, String code, String name, String description, Instant now) {
        try {
            return jdbc.sql("""
                            INSERT INTO user_group (id, created_at, updated_at, version, code, name, description, built_in)
                            VALUES (?, ?, ?, 0, ?, ?, ?, FALSE)
                            """)
                    .params(bytes(id), utc(now), utc(now), code, name, description)
                    .update() == 1;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public boolean updateGroup(UUID id, String name, String description, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE user_group SET name = ?, description = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ?
                        """)
                .params(name, description, utc(now), bytes(id), expectedVersion)
                .update() == 1;
    }

    @Override
    public boolean touchGroup(UUID id, int expectedVersion, Instant now) {
        return jdbc.sql("UPDATE user_group SET version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(utc(now), bytes(id), expectedVersion)
                .update() == 1;
    }

    @Override
    public void replaceGroupRoles(UUID groupId, Set<UUID> roleIds) {
        jdbc.sql("DELETE FROM group_role WHERE group_id = ?").param(bytes(groupId)).update();
        for (UUID roleId : roleIds) {
            jdbc.sql("INSERT INTO group_role (group_id, role_id) VALUES (?, ?)").params(bytes(groupId), bytes(roleId))
                    .update();
        }
    }

    @Override
    public void deleteGroup(UUID groupId) {
        jdbc.sql("DELETE FROM group_role WHERE group_id = ?").param(bytes(groupId)).update();
        jdbc.sql("DELETE FROM user_group WHERE id = ? AND built_in = FALSE").param(bytes(groupId)).update();
    }

    @Override
    public boolean insertRole(UUID id, String code, String name, Instant now) {
        try {
            return jdbc.sql("""
                            INSERT INTO iam_role (id, created_at, updated_at, version, code, name, built_in)
                            VALUES (?, ?, ?, 0, ?, ?, FALSE)
                            """)
                    .params(bytes(id), utc(now), utc(now), code, name)
                    .update() == 1;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public boolean updateRole(UUID id, String name, int expectedVersion, Instant now) {
        return jdbc.sql("""
                        UPDATE iam_role SET name = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ? AND built_in = FALSE
                        """)
                .params(name, utc(now), bytes(id), expectedVersion)
                .update() == 1;
    }

    @Override
    public boolean touchRole(UUID id, int expectedVersion, Instant now) {
        return jdbc.sql("UPDATE iam_role SET version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(utc(now), bytes(id), expectedVersion)
                .update() == 1;
    }

    @Override
    public void replaceRolePermissions(UUID roleId, Set<String> permissions) {
        jdbc.sql("DELETE FROM role_permission WHERE role_id = ?").param(bytes(roleId)).update();
        for (String code : permissions) {
            jdbc.sql("INSERT INTO role_permission (role_id, permission_code) VALUES (?, ?)").params(bytes(roleId), code)
                    .update();
        }
    }

    @Override
    public void deleteRole(UUID roleId) {
        jdbc.sql("DELETE FROM role_permission WHERE role_id = ?").param(bytes(roleId)).update();
        jdbc.sql("DELETE FROM iam_role WHERE id = ? AND built_in = FALSE").param(bytes(roleId)).update();
    }

    @Override
    public void bumpAuthorizationOfGroup(UUID groupId) {
        jdbc.sql("""
                        UPDATE app_user SET authorization_version = authorization_version + 1
                        WHERE id IN (SELECT user_id FROM user_group_member WHERE group_id = ?)
                        """)
                .param(bytes(groupId))
                .update();
        jdbc.sql("""
                        UPDATE operator_account SET authorization_version = authorization_version + 1
                        WHERE id IN (SELECT operator_id FROM operator_group_member WHERE group_id = ?)
                        """)
                .param(bytes(groupId))
                .update();
    }

    @Override
    public void bumpAuthorizationOfRole(UUID roleId) {
        jdbc.sql("""
                        UPDATE app_user SET authorization_version = authorization_version + 1
                        WHERE id IN (SELECT m.user_id FROM user_group_member m
                                     JOIN group_role gr ON gr.group_id = m.group_id WHERE gr.role_id = ?)
                        """)
                .param(bytes(roleId))
                .update();
        jdbc.sql("""
                        UPDATE operator_account SET authorization_version = authorization_version + 1
                        WHERE id IN (SELECT m.operator_id FROM operator_group_member m
                                     JOIN group_role gr ON gr.group_id = m.group_id WHERE gr.role_id = ?)
                        """)
                .param(bytes(roleId))
                .update();
    }

    private static List<String> split(String csv) {
        return csv == null || csv.isEmpty() ? List.of() : Arrays.asList(csv.split(","));
    }
}
