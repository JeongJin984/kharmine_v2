package com.kharmine.common.application.iam;

import com.kharmine.common.application.admin.OperatorGuard;
import com.kharmine.common.application.iam.IamAdminStore.Group;
import com.kharmine.common.application.iam.IamAdminStore.Role;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 그룹·역할 관리 (admin SPEC A2, WEB 2.2). 모든 변경은 {@code iam:manage} + 사유이고, 화면에서 재인증·버전을 확인한다.
 *
 * <ul>
 *   <li>작업자가 갖지 않은 권한은 남에게도 자신에게도 줄 수 없다(AT-53). 새로 생기는 권한만 본다.</li>
 *   <li>기본 역할은 읽기 전용이다. 기본 그룹은 이름·설명을 바꾸거나 지울 수 없고, {@code GROUP_MEMBERS}는 역할 연결도
 *       바꿀 수 없고 멤버를 뺄 수 없다.</li>
 *   <li>사용 중인 역할(그룹에 붙음)·그룹(멤버 있음)은 지울 수 없다.</li>
 *   <li>모든 변경은 {@code iam_guard}를 먼저 잠그고, 끝에 {@code iam:manage}를 가진 활성 사용자가 남는지 확인한다(INV-18).</li>
 *   <li>권한이 바뀐 사용자의 {@code authorization_version}을 같은 트랜잭션에서 올린다.</li>
 * </ul>
 */
@Service
public class IamManagementService {

    public static final int MEMBER_DISPLAY_LIMIT = 500;
    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{2,63}");

    public record GroupDetail(Group group, List<Role> roles, Set<UUID> roleIds, List<IamAdminStore.Member> members,
            boolean membersTruncated) {
    }

    public record RoleDetail(Role role, List<IamAdminStore.Permission> permissions) {
    }

    private final IamStore iam;
    private final IamAdminStore store;
    private final UserAccountStore users;
    private final OperatorGuard guard;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public IamManagementService(
            IamStore iam, IamAdminStore store, UserAccountStore users, OperatorGuard guard, AuditLog audit, Ids ids,
            Clock clock) {
        this.iam = iam;
        this.store = store;
        this.users = users;
        this.guard = guard;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 조회 ---

    @Transactional(readOnly = true)
    public List<Group> groups() {
        return store.groups();
    }

    @Transactional(readOnly = true)
    public GroupDetail group(UUID groupId) {
        Group group = store.group(groupId).orElseThrow(OperatorGuard::notFound);
        List<IamAdminStore.Member> members = store.members(groupId, MEMBER_DISPLAY_LIMIT);
        return new GroupDetail(group, store.roles(), store.roleIdsOfGroup(groupId), members,
                group.memberCount() > members.size());
    }

    @Transactional(readOnly = true)
    public List<Role> roles() {
        return store.roles();
    }

    @Transactional(readOnly = true)
    public RoleDetail role(UUID roleId) {
        return new RoleDetail(store.role(roleId).orElseThrow(OperatorGuard::notFound), store.permissions());
    }

    @Transactional(readOnly = true)
    public List<IamAdminStore.Permission> permissions() {
        return store.permissions();
    }

    // --- 그룹 ---

    @Transactional
    public UUID createGroup(UUID actorId, String code, String name, String description, String reason, String requestId) {
        iam.lockGuard();
        guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        String cleanCode = code(code);
        String cleanName = name(name);
        String cleanDescription = description(description);
        UUID id = ids.next();
        if (!store.insertGroup(id, cleanCode, cleanName, cleanDescription, clock.instant())) {
            throw invalid("이미 있는 그룹 코드입니다.", "code");
        }
        audit.success(actorId, "IAM_GROUP_CREATE", "GROUP", id.toString(), why, requestId, null,
                Map.of("code", cleanCode, "name", cleanName));
        return id;
    }

    @Transactional
    public void updateGroup(
            UUID actorId, UUID groupId, int expectedVersion, String name, String description, String reason,
            String requestId) {
        iam.lockGuard();
        guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Group group = store.lockGroup(groupId).orElseThrow(OperatorGuard::notFound);
        if (group.builtIn()) {
            throw forbidden("기본 그룹은 이름·설명을 바꿀 수 없습니다.");
        }
        String cleanName = name(name);
        String cleanDescription = description(description);
        if (!store.updateGroup(groupId, cleanName, cleanDescription, expectedVersion, clock.instant())) {
            throw conflict();
        }
        audit.success(actorId, "IAM_GROUP_UPDATE", "GROUP", groupId.toString(), why, requestId,
                Map.of("name", group.name()), Map.of("name", cleanName));
    }

    /** 그룹에 붙은 역할을 통째로 바꾼다. */
    @Transactional
    public void replaceGroupRoles(
            UUID actorId, UUID groupId, int expectedVersion, Set<UUID> roleIds, String reason, String requestId) {
        iam.lockGuard();
        Set<String> actorPermissions = guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Group group = store.lockGroup(groupId).orElseThrow(OperatorGuard::notFound);
        if (Permissions.GROUP_MEMBERS.equals(group.code())) {
            throw forbidden("회원 그룹의 역할 연결은 바꿀 수 없습니다.");
        }
        Set<UUID> known = store.roles().stream().map(Role::id).collect(Collectors.toSet());
        Set<UUID> wanted = roleIds == null ? Set.of() : new HashSet<>(roleIds);
        if (!known.containsAll(wanted)) {
            throw invalid("없는 역할이 있습니다.", "roleIds");
        }
        Set<String> before = store.permissionsOfRoles(store.roleIdsOfGroup(groupId));
        Set<String> after = store.permissionsOfRoles(wanted);
        requireGrantable(actorId, actorPermissions, after, before, "IAM_GROUP_ROLES_REPLACE", "GROUP", groupId, why,
                requestId);
        if (!store.touchGroup(groupId, expectedVersion, clock.instant())) {
            throw conflict();
        }
        List<String> rolesBefore = group.roleCodes();
        store.replaceGroupRoles(groupId, wanted);
        store.bumpAuthorizationOfGroup(groupId);
        requireAnIamManagerRemains();
        audit.success(actorId, "IAM_GROUP_ROLES_REPLACE", "GROUP", groupId.toString(), why, requestId,
                Map.of("roles", rolesBefore, "permissions", new TreeSet<>(before)),
                Map.of("roles", store.group(groupId).orElseThrow().roleCodes(), "permissions", new TreeSet<>(after)));
    }

    /**
     * 그룹 멤버를 통째로 바꾼다. {@code keep}은 남길 기존 멤버, {@code additions}는 더할 사용자(이메일 전체 또는 닉네임,
     * 한 줄에 하나)다. 찾지 못한 사용자가 있으면 아무것도 바꾸지 않는다.
     */
    @Transactional
    public void replaceGroupMembers(
            UUID actorId, UUID groupId, int expectedVersion, Set<UUID> keep, List<String> additions, String reason,
            String requestId) {
        iam.lockGuard();
        Set<String> actorPermissions = guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Group group = store.lockGroup(groupId).orElseThrow(OperatorGuard::notFound);
        Set<UUID> current = store.memberIds(groupId);
        Set<UUID> wanted = new HashSet<>(keep == null ? Set.of() : keep);
        wanted.retainAll(current);
        List<String> unknown = new ArrayList<>();
        for (String line : additions == null ? List.<String>of() : additions) {
            String value = line == null ? "" : line.strip();
            if (value.isEmpty()) {
                continue;
            }
            resolveUser(value).ifPresentOrElse(wanted::add, () -> unknown.add(value));
        }
        if (!unknown.isEmpty()) {
            throw invalid("찾을 수 없는 사용자가 있습니다: " + String.join(", ", unknown), "additions");
        }
        Set<UUID> added = new HashSet<>(wanted);
        added.removeAll(current);
        Set<UUID> removed = new HashSet<>(current);
        removed.removeAll(wanted);
        if (Permissions.GROUP_MEMBERS.equals(group.code()) && !removed.isEmpty()) {
            throw forbidden("회원 그룹 소속은 뺄 수 없습니다.");
        }
        if (!added.isEmpty()) {
            requireGrantable(actorId, actorPermissions, iam.permissionsOfGroup(groupId), Set.of(),
                    "IAM_GROUP_MEMBERS_REPLACE", "GROUP", groupId, why, requestId);
        }
        if (!store.touchGroup(groupId, expectedVersion, clock.instant())) {
            throw conflict();
        }
        Instant now = clock.instant();
        for (UUID userId : added) {
            iam.addMember(groupId, userId, now);
            users.bumpAuthorizationVersion(userId);
        }
        for (UUID userId : removed) {
            iam.removeMember(groupId, userId);
            users.bumpAuthorizationVersion(userId);
        }
        requireAnIamManagerRemains();
        audit.success(actorId, "IAM_GROUP_MEMBERS_REPLACE", "GROUP", groupId.toString(), why, requestId,
                Map.of("memberCount", current.size()),
                Map.of("memberCount", wanted.size(), "added", ids(added), "removed", ids(removed)));
    }

    @Transactional
    public void deleteGroup(UUID actorId, UUID groupId, int expectedVersion, String reason, String requestId) {
        iam.lockGuard();
        guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Group group = store.lockGroup(groupId).orElseThrow(OperatorGuard::notFound);
        if (group.builtIn()) {
            throw forbidden("기본 그룹은 지울 수 없습니다.");
        }
        if (group.version() != expectedVersion) {
            throw conflict();
        }
        if (group.memberCount() > 0) {
            throw invalid("멤버가 있는 그룹은 지울 수 없습니다. 멤버를 먼저 옮겨 주세요.", null);
        }
        store.deleteGroup(groupId);
        audit.success(actorId, "IAM_GROUP_DELETE", "GROUP", groupId.toString(), why, requestId,
                Map.of("code", group.code(), "roles", group.roleCodes()), null);
    }

    // --- 역할 ---

    @Transactional
    public UUID createRole(UUID actorId, String code, String name, String reason, String requestId) {
        iam.lockGuard();
        guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        String cleanCode = code(code);
        String cleanName = name(name);
        UUID id = ids.next();
        if (!store.insertRole(id, cleanCode, cleanName, clock.instant())) {
            throw invalid("이미 있는 역할 코드입니다.", "code");
        }
        audit.success(actorId, "IAM_ROLE_CREATE", "ROLE", id.toString(), why, requestId, null,
                Map.of("code", cleanCode, "name", cleanName));
        return id;
    }

    @Transactional
    public void updateRole(UUID actorId, UUID roleId, int expectedVersion, String name, String reason, String requestId) {
        iam.lockGuard();
        guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Role role = store.lockRole(roleId).orElseThrow(OperatorGuard::notFound);
        if (role.builtIn()) {
            throw forbidden("기본 역할은 바꿀 수 없습니다.");
        }
        String cleanName = name(name);
        if (!store.updateRole(roleId, cleanName, expectedVersion, clock.instant())) {
            throw conflict();
        }
        audit.success(actorId, "IAM_ROLE_UPDATE", "ROLE", roleId.toString(), why, requestId,
                Map.of("name", role.name()), Map.of("name", cleanName));
    }

    /** 역할 권한을 통째로 바꾼다. 권한은 고정 목록(iam_permission) 안에서만. */
    @Transactional
    public void replaceRolePermissions(
            UUID actorId, UUID roleId, int expectedVersion, Set<String> permissions, String reason, String requestId) {
        iam.lockGuard();
        Set<String> actorPermissions = guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Role role = store.lockRole(roleId).orElseThrow(OperatorGuard::notFound);
        if (role.builtIn()) {
            throw forbidden("기본 역할의 권한은 바꿀 수 없습니다.");
        }
        Set<String> known = store.permissions().stream().map(IamAdminStore.Permission::code).collect(Collectors.toSet());
        Set<String> wanted = permissions == null ? Set.of() : new TreeSet<>(permissions);
        if (!known.containsAll(wanted)) {
            throw invalid("없는 권한이 있습니다.", "permissions");
        }
        Set<String> before = new TreeSet<>(role.permissions());
        requireGrantable(actorId, actorPermissions, wanted, before, "IAM_ROLE_PERMISSIONS_REPLACE", "ROLE", roleId,
                why, requestId);
        if (!store.touchRole(roleId, expectedVersion, clock.instant())) {
            throw conflict();
        }
        store.replaceRolePermissions(roleId, wanted);
        store.bumpAuthorizationOfRole(roleId);
        requireAnIamManagerRemains();
        audit.success(actorId, "IAM_ROLE_PERMISSIONS_REPLACE", "ROLE", roleId.toString(), why, requestId,
                Map.of("permissions", before), Map.of("permissions", wanted));
    }

    @Transactional
    public void deleteRole(UUID actorId, UUID roleId, int expectedVersion, String reason, String requestId) {
        iam.lockGuard();
        guard.require(actorId, Permissions.IAM_MANAGE);
        String why = OperatorGuard.reason(reason);
        Role role = store.lockRole(roleId).orElseThrow(OperatorGuard::notFound);
        if (role.builtIn()) {
            throw forbidden("기본 역할은 지울 수 없습니다.");
        }
        if (role.version() != expectedVersion) {
            throw conflict();
        }
        if (role.groupCount() > 0) {
            throw invalid("그룹에 연결된 역할은 지울 수 없습니다. 그룹에서 먼저 떼어 주세요.", null);
        }
        store.deleteRole(roleId);
        audit.success(actorId, "IAM_ROLE_DELETE", "ROLE", roleId.toString(), why, requestId,
                Map.of("code", role.code(), "permissions", role.permissions()), null);
    }

    // --- 규칙 ---

    /** 새로 생기는 권한(after − before)이 모두 작업자에게 있어야 한다. 아니면 거부를 감사 로그에 남기고 403. */
    private void requireGrantable(
            UUID actorId, Set<String> actorPermissions, Set<String> after, Set<String> before, String action,
            String targetType, UUID targetId, String reason, String requestId) {
        Set<String> granted = new TreeSet<>(after);
        granted.removeAll(before);
        if (!actorPermissions.containsAll(granted)) {
            audit.denied(actorId, action, targetType, targetId.toString(), reason, requestId);
            throw forbidden("본인에게 없는 권한은 줄 수 없습니다.");
        }
    }

    private void requireAnIamManagerRemains() {
        if (iam.countActiveIamManagers() == 0) {
            throw new DomainException(
                    ErrorCode.LAST_IAM_ADMIN_REQUIRED, "권한을 관리할 수 있는 관리자가 한 명은 남아 있어야 합니다.");
        }
    }

    /** 이메일 전체(@ 포함) 또는 닉네임 전체로 사용자를 찾는다. */
    private java.util.Optional<UUID> resolveUser(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return normalized.contains("@")
                ? store.userIdByEmailNormalized(normalized)
                : store.userIdByNicknameNormalized(normalized);
    }

    private static List<String> ids(Set<UUID> values) {
        return values.stream().map(UUID::toString).sorted().toList();
    }

    private static String code(String code) {
        String clean = code == null ? "" : code.strip();
        if (!CODE.matcher(clean).matches()) {
            throw invalid("코드는 영문 대문자로 시작하는 대문자·숫자·_ 3~64자입니다.", "code");
        }
        return clean;
    }

    private static String name(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty() || clean.length() > 60) {
            throw invalid("이름은 1~60자로 입력해 주세요.", "name");
        }
        return clean;
    }

    private static String description(String description) {
        String clean = description == null ? "" : description.strip();
        if (clean.length() > 500) {
            throw invalid("설명은 500자 이하로 입력해 주세요.", "description");
        }
        return clean.isEmpty() ? null : clean;
    }

    private static DomainException invalid(String message, String field) {
        Map<String, String> details = new HashMap<>();
        if (field != null) {
            details.put("field", field);
        }
        return new DomainException(ErrorCode.INVALID_REQUEST, message, details);
    }

    private static DomainException forbidden(String message) {
        return new DomainException(ErrorCode.FORBIDDEN, message);
    }

    private static DomainException conflict() {
        return new DomainException(ErrorCode.VERSION_CONFLICT, "다른 사람이 먼저 바꿨습니다.");
    }
}
