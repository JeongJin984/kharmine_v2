package com.kharmine.common.persistence.iam;

import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.domain.id.UuidV7;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 권한은 캐시하지 않고 매번 읽는다. 그래서 권한을 빼면 다음 요청부터 바로 막힌다 (admin SPEC A1). */
@Repository
class JdbcIamStore implements IamStore {

    private final JdbcClient jdbc;

    JdbcIamStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> permissionsOf(UUID userId) {
        return new HashSet<>(jdbc.sql("""
                        SELECT DISTINCT rp.permission_code
                        FROM user_group_member m
                        JOIN group_role gr ON gr.group_id = m.group_id
                        JOIN role_permission rp ON rp.role_id = gr.role_id
                        WHERE m.user_id = ?
                        """)
                .param(UuidV7.toBytes(userId))
                .query(String.class)
                .list());
    }

    @Override
    public Set<String> permissionsOfGroup(UUID groupId) {
        return new HashSet<>(jdbc.sql("""
                        SELECT DISTINCT rp.permission_code
                        FROM group_role gr
                        JOIN role_permission rp ON rp.role_id = gr.role_id
                        WHERE gr.group_id = ?
                        """)
                .param(UuidV7.toBytes(groupId))
                .query(String.class)
                .list());
    }

    @Override
    public Set<String> groupCodesOf(UUID userId) {
        return new HashSet<>(jdbc.sql("""
                        SELECT g.code FROM user_group_member m JOIN user_group g ON g.id = m.group_id
                        WHERE m.user_id = ?
                        """)
                .param(UuidV7.toBytes(userId))
                .query(String.class)
                .list());
    }

    @Override
    public Optional<GroupRef> findGroupByCode(String code) {
        return jdbc.sql("SELECT id, code, built_in FROM user_group WHERE code = ?")
                .param(code)
                .query((rs, rowNum) -> new GroupRef(
                        UuidV7.fromBytes(rs.getBytes("id")), rs.getString("code"), rs.getBoolean("built_in")))
                .optional();
    }

    @Override
    public Optional<GroupRef> findGroupById(UUID id) {
        return jdbc.sql("SELECT id, code, built_in FROM user_group WHERE id = ?")
                .param(UuidV7.toBytes(id))
                .query((rs, rowNum) -> new GroupRef(
                        UuidV7.fromBytes(rs.getBytes("id")), rs.getString("code"), rs.getBoolean("built_in")))
                .optional();
    }

    @Override
    public void lockGuard() {
        jdbc.sql("SELECT version FROM iam_guard WHERE singleton_key = 'GLOBAL' FOR UPDATE")
                .query(Integer.class)
                .single();
    }

    @Override
    public int countActiveIamManagers() {
        return jdbc.sql("""
                        SELECT COUNT(DISTINCT o.id)
                        FROM operator_account o
                        JOIN operator_group_member m ON m.operator_id = o.id
                        JOIN group_role gr ON gr.group_id = m.group_id
                        JOIN role_permission rp ON rp.role_id = gr.role_id
                        WHERE o.account_status = 'ACTIVE' AND rp.permission_code = ?
                        """)
                .param(Permissions.IAM_MANAGE)
                .query(Integer.class)
                .single();
    }

    @Override
    public boolean addMember(UUID groupId, UUID userId, Instant now) {
        try {
            return jdbc.sql("INSERT INTO user_group_member (group_id, user_id, created_at) VALUES (?, ?, ?)")
                    .params(UuidV7.toBytes(groupId), UuidV7.toBytes(userId),
                            LocalDateTime.ofInstant(now.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC))
                    .update() == 1;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public boolean removeMember(UUID groupId, UUID userId) {
        return jdbc.sql("DELETE FROM user_group_member WHERE group_id = ? AND user_id = ?")
                .params(UuidV7.toBytes(groupId), UuidV7.toBytes(userId))
                .update() == 1;
    }

    @Override
    public Set<String> permissionsOfOperator(UUID operatorId) {
        return new HashSet<>(jdbc.sql("""
                        SELECT DISTINCT rp.permission_code
                        FROM operator_group_member m
                        JOIN group_role gr ON gr.group_id = m.group_id
                        JOIN role_permission rp ON rp.role_id = gr.role_id
                        WHERE m.operator_id = ?
                        """)
                .param(UuidV7.toBytes(operatorId))
                .query(String.class)
                .list());
    }

    @Override
    public Set<String> groupCodesOfOperator(UUID operatorId) {
        return new HashSet<>(jdbc.sql("""
                        SELECT g.code FROM operator_group_member m JOIN user_group g ON g.id = m.group_id
                        WHERE m.operator_id = ?
                        """)
                .param(UuidV7.toBytes(operatorId))
                .query(String.class)
                .list());
    }

    @Override
    public boolean addOperatorMember(UUID groupId, UUID operatorId, Instant now) {
        try {
            jdbc.sql("INSERT INTO operator_group_member (group_id, operator_id, created_at) VALUES (?, ?, ?)")
                    .params(UuidV7.toBytes(groupId), UuidV7.toBytes(operatorId),
                            LocalDateTime.ofInstant(now.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC))
                    .update();
        } catch (DuplicateKeyException e) {
            return false;
        }
        bumpOperator(operatorId);
        return true;
    }

    @Override
    public boolean removeOperatorMember(UUID groupId, UUID operatorId) {
        boolean removed = jdbc.sql("DELETE FROM operator_group_member WHERE group_id = ? AND operator_id = ?")
                .params(UuidV7.toBytes(groupId), UuidV7.toBytes(operatorId))
                .update() == 1;
        if (removed) {
            bumpOperator(operatorId);
        }
        return removed;
    }

    private void bumpOperator(UUID operatorId) {
        jdbc.sql("UPDATE operator_account SET authorization_version = authorization_version + 1 WHERE id = ?")
                .param(UuidV7.toBytes(operatorId))
                .update();
    }
}
