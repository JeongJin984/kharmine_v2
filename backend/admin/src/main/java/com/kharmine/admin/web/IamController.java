package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.common.application.iam.IamManagementService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 그룹·역할 관리 (admin WEB 2.2, SPEC A2). 모든 변경은 {@code iam:manage} + 재인증 + 사유, 수정은 버전 숨김 필드로 충돌을
 * 검사한다. 권한 목록은 역할 화면 안의 체크박스로만 보여 준다(새 권한을 만드는 화면은 없다).
 */
@Controller
class IamController {

    private final IamManagementService iam;
    private final AdminForms forms;

    IamController(IamManagementService iam, AdminForms forms) {
        this.iam = iam;
        this.forms = forms;
    }

    // --- 그룹 ---

    @GetMapping("/admin/groups")
    String groups(Model model) {
        model.addAttribute("groups", iam.groups());
        return "admin/groups";
    }

    @GetMapping("/admin/groups/new")
    String newGroup() {
        return "admin/group-new";
    }

    @PostMapping("/admin/groups")
    String createGroup(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        return forms.submit(user, request, token, Submission.reauthenticated("/admin/groups/new", "그룹을 만들었습니다."),
                flash, () -> "/admin/groups/" + iam.createGroup(user.operatorId(), code, name, description, reason,
                        AdminForms.requestId(request)));
    }

    @GetMapping("/admin/groups/{groupId}")
    String group(@PathVariable String groupId, Model model) {
        model.addAttribute("detail", iam.group(AdminIds.parse(groupId)));
        model.addAttribute("membersGroup", Permissions.GROUP_MEMBERS);
        return "admin/group";
    }

    @PostMapping("/admin/groups/{groupId}")
    String updateGroup(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String groupId,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(groupId);
        String page = "/admin/groups/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "그룹 정보를 바꿨습니다."), flash, () -> {
            iam.updateGroup(user.operatorId(), id, AdminForms.version(version), name, description, reason,
                    AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/groups/{groupId}/roles")
    String replaceGroupRoles(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String groupId,
            @RequestParam(required = false) String version,
            @RequestParam(name = "roleId", required = false) List<String> roleIds,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(groupId);
        String page = "/admin/groups/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "그룹 역할을 바꿨습니다."), flash, () -> {
            iam.replaceGroupRoles(user.operatorId(), id, AdminForms.version(version), uuids(roleIds), reason,
                    AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/groups/{groupId}/members")
    String replaceGroupMembers(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String groupId,
            @RequestParam(required = false) String version,
            @RequestParam(name = "keep", required = false) List<String> keep,
            @RequestParam(required = false) String additions,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(groupId);
        String page = "/admin/groups/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "그룹 멤버를 바꿨습니다."), flash, () -> {
            List<String> lines = additions == null ? List.of() : Arrays.asList(additions.split("\\R"));
            if (lines.size() > 100) {
                throw new DomainException(ErrorCode.INVALID_REQUEST, "한 번에 100명까지 더할 수 있습니다.");
            }
            iam.replaceGroupMembers(user.operatorId(), id, AdminForms.version(version), uuids(keep), lines, reason,
                    AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/groups/{groupId}/delete")
    String deleteGroup(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String groupId,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(groupId);
        return forms.submit(user, request, token, Submission.reauthenticated("/admin/groups/" + id, "그룹을 지웠습니다."),
                flash, () -> {
                    iam.deleteGroup(user.operatorId(), id, AdminForms.version(version), reason,
                            AdminForms.requestId(request));
                    return "/admin/groups";
                });
    }

    // --- 역할 ---

    @GetMapping("/admin/roles")
    String roles(Model model) {
        model.addAttribute("roles", iam.roles());
        return "admin/roles";
    }

    @GetMapping("/admin/roles/new")
    String newRole() {
        return "admin/role-new";
    }

    @PostMapping("/admin/roles")
    String createRole(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        return forms.submit(user, request, token, Submission.reauthenticated("/admin/roles/new", "역할을 만들었습니다."),
                flash, () -> "/admin/roles/" + iam.createRole(user.operatorId(), code, name, reason,
                        AdminForms.requestId(request)));
    }

    @GetMapping("/admin/roles/{roleId}")
    String role(@PathVariable String roleId, Model model) {
        model.addAttribute("detail", iam.role(AdminIds.parse(roleId)));
        model.addAttribute("operationPermissions", Set.of(
                Permissions.ADMIN_ACCESS, Permissions.USER_READ, Permissions.USER_SUSPEND, Permissions.SESSION_READ_ANY,
                Permissions.SESSION_REVOKE_ANY, Permissions.COMMUNITY_MODERATE, Permissions.BATCH_READ,
                Permissions.BATCH_RUN, Permissions.BATCH_CONFIGURE, Permissions.IAM_MANAGE, Permissions.AUDIT_READ));
        return "admin/role";
    }

    @PostMapping("/admin/roles/{roleId}")
    String updateRole(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String roleId,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(roleId);
        String page = "/admin/roles/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "역할 이름을 바꿨습니다."), flash, () -> {
            iam.updateRole(user.operatorId(), id, AdminForms.version(version), name, reason, AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/roles/{roleId}/permissions")
    String replaceRolePermissions(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String roleId,
            @RequestParam(required = false) String version,
            @RequestParam(name = "permission", required = false) List<String> permissions,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(roleId);
        String page = "/admin/roles/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "역할 권한을 바꿨습니다."), flash, () -> {
            iam.replaceRolePermissions(user.operatorId(), id, AdminForms.version(version),
                    permissions == null ? Set.of() : new HashSet<>(permissions), reason, AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/roles/{roleId}/delete")
    String deleteRole(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String roleId,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(roleId);
        return forms.submit(user, request, token, Submission.reauthenticated("/admin/roles/" + id, "역할을 지웠습니다."),
                flash, () -> {
                    iam.deleteRole(user.operatorId(), id, AdminForms.version(version), reason, AdminForms.requestId(request));
                    return "/admin/roles";
                });
    }

    private static Set<UUID> uuids(List<String> values) {
        Set<UUID> result = new HashSet<>();
        if (values != null) {
            for (String value : values) {
                try {
                    result.add(UUID.fromString(value));
                } catch (IllegalArgumentException e) {
                    throw new DomainException(ErrorCode.INVALID_REQUEST, "폼이 올바르지 않습니다. 화면을 새로 열어 주세요.");
                }
            }
        }
        return result;
    }
}
