package com.kharmine.common.application.iam;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 그룹·역할 관리 화면의 저장소 (admin SPEC A2, DB 1장). 구현은 persistence 패키지. */
public interface IamAdminStore {

    record Group(
            UUID id, String code, String name, String description, boolean builtIn, int version,
            List<String> roleCodes, int memberCount) {
    }

    record Role(UUID id, String code, String name, boolean builtIn, int version, List<String> permissions,
            int groupCount) {
    }

    /** 회원 그룹이면 회원(닉네임·마스킹한 이메일), 그 밖의 그룹이면 운영자(이름·이메일). */
    record Member(UUID userId, String nickname, String maskedEmail, String accountStatus) {
    }

    record Permission(String code, String description) {
    }

    List<Group> groups();

    Optional<Group> group(UUID groupId);

    /** 그룹 행을 잠근다(같은 그룹 동시 변경을 줄 세운다). */
    Optional<Group> lockGroup(UUID groupId);

    Set<UUID> roleIdsOfGroup(UUID groupId);

    /** 멤버가 {@code limit}명을 넘으면 앞의 {@code limit}명만. */
    List<Member> members(UUID groupId, int limit);

    /** 그 그룹에 속한 운영자. */
    Set<UUID> memberIds(UUID groupId);

    List<Role> roles();

    Optional<Role> role(UUID roleId);

    Optional<Role> lockRole(UUID roleId);

    Set<String> permissionsOfRoles(Set<UUID> roleIds);

    List<Permission> permissions();

    Optional<UUID> operatorIdByEmailNormalized(String emailNormalized);

    /** 코드가 겹치면 false. */
    boolean insertGroup(UUID id, String code, String name, String description, Instant now);

    /** 버전이 같을 때만 바꾸고 버전을 올린다. 다르면 false. */
    boolean updateGroup(UUID id, String name, String description, int expectedVersion, Instant now);

    /** 버전이 같을 때만 버전을 올린다(역할·멤버 일괄 교체의 충돌 검사). */
    boolean touchGroup(UUID id, int expectedVersion, Instant now);

    void replaceGroupRoles(UUID groupId, Set<UUID> roleIds);

    void deleteGroup(UUID groupId);

    boolean insertRole(UUID id, String code, String name, Instant now);

    boolean updateRole(UUID id, String name, int expectedVersion, Instant now);

    boolean touchRole(UUID id, int expectedVersion, Instant now);

    void replaceRolePermissions(UUID roleId, Set<String> permissions);

    void deleteRole(UUID roleId);

    /** 그 그룹 멤버 전원의 authorization_version을 올린다(다음 요청부터 새 권한, admin ARCH 1장). */
    void bumpAuthorizationOfGroup(UUID groupId);

    /** 그 역할이 붙은 그룹들의 멤버 전원. */
    void bumpAuthorizationOfRole(UUID roleId);
}
