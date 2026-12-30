package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminFormat;
import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.admin.web.support.ReturnPaths;
import com.kharmine.common.application.admin.AdminDirectory;
import com.kharmine.common.application.community.CommunityModerationService;
import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.application.identity.MfaStore;
import com.kharmine.common.application.identity.PasswordLinks;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 사용자 목록·상세, 계정 만들기·비밀번호 설정 링크, 정지·해제·커뮤니티 제한 (admin WEB 2.3, SPEC A3).
 * 금융정보는 보여 주지 않는다.
 * 그룹 변경은 그룹 화면에서 한다(여기서는 링크만).
 */
@Controller
class UserAdminController {

    private final AdminDirectory directory;
    private final IamAdminService iamAdmin;
    private final CommunityModerationService moderation;
    private final MfaStore mfa;
    private final AdminForms forms;
    private final String publicOrigin;

    UserAdminController(
            AdminDirectory directory, IamAdminService iamAdmin, CommunityModerationService moderation, MfaStore mfa,
            AdminForms forms, @Value("${APP_PUBLIC_ORIGIN:http://localhost:8088}") String publicOrigin) {
        this.directory = directory;
        this.iamAdmin = iamAdmin;
        this.moderation = moderation;
        this.mfa = mfa;
        this.forms = forms;
        this.publicOrigin = publicOrigin;
    }

    @GetMapping("/admin/users")
    String list(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String group,
            @RequestParam(required = false) String page,
            Model model) {
        model.addAttribute("users", directory.users(status, group, q, AdminIds.page(page)));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("status", status == null ? "" : status);
        model.addAttribute("group", group == null ? "" : group);
        model.addAttribute("statuses", AccountStatus.values());
        return "admin/users";
    }

    @GetMapping("/admin/users/new")
    String newUser() {
        return "admin/user-new";
    }

    /**
     * 계정을 만들고 비밀번호 설정 링크를 한 번 보여 준다 (ADR 0036). 링크는 이 응답에만 있다.
     * 리다이렉트하면 세션(DB)에 평문으로 남으므로 바로 그린다. 운영자가 사용자에게 직접 전달한다.
     */
    @PostMapping("/admin/users")
    String createUser(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String nickname,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash,
            Model model) {
        return forms.submitShowingOnce(user, request, token, Submission.reauthenticated("/admin/users/new", ""), flash,
                () -> iamAdmin.createUser(user.userId(), email, nickname, reason, AdminForms.requestId(request)),
                invited -> showLink(model, invited.userId(), invited.token(), true));
    }

    /** 비밀번호 설정 링크를 새로 낸다. 비밀번호를 잊은 사용자도 이 경로다. 앞서 낸 링크는 못 쓰게 된다. */
    @PostMapping("/admin/users/{userId}/password-link")
    String issuePasswordLink(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String userId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash,
            Model model) {
        UUID id = AdminIds.parse(userId);
        return forms.submitShowingOnce(user, request, token, Submission.reauthenticated("/admin/users/" + id, ""),
                flash,
                () -> iamAdmin.issuePasswordLink(user.userId(), id, reason, AdminForms.requestId(request)),
                linkToken -> showLink(model, id, linkToken, false));
    }

    private String showLink(Model model, UUID userId, String linkToken, boolean created) {
        model.addAttribute("passwordLink", PasswordLinks.of(publicOrigin, linkToken));
        model.addAttribute("userId", userId);
        model.addAttribute("created", created);
        return "admin/password-link";
    }

    @GetMapping("/admin/users/{userId}")
    String detail(@PathVariable String userId, Model model) {
        UUID id = AdminIds.parse(userId);
        model.addAttribute("detail", directory.user(id).orElseThrow(AdminIds::notFound));
        model.addAttribute("mfaEnrolled", mfa.isEnrolled(id));
        return "admin/user";
    }

    @PostMapping("/admin/users/{userId}/suspend")
    String suspend(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String userId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(userId);
        String page = "/admin/users/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "계정을 정지했습니다. 기존 세션은 끊겼습니다."),
                flash, () -> {
                    iamAdmin.suspendUser(user.userId(), id, reason, AdminForms.requestId(request));
                    return page;
                });
    }

    @PostMapping("/admin/users/{userId}/unsuspend")
    String unsuspend(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String userId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(userId);
        String page = "/admin/users/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "정지를 해제했습니다."), flash, () -> {
            iamAdmin.unsuspendUser(user.userId(), id, reason, AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/users/{userId}/mfa-reset")
    String resetMfa(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String userId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(userId);
        String page = "/admin/users/" + id;
        return forms.submit(user, request, token,
                Submission.reauthenticated(page, "2단계 인증을 초기화했습니다. 기존 세션은 끊겼습니다."), flash, () -> {
                    iamAdmin.resetMfa(user.userId(), id, reason, AdminForms.requestId(request));
                    return page;
                });
    }

    @PostMapping("/admin/users/{userId}/community-restriction")
    String restrict(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String userId,
            @RequestParam(required = false) String until,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String returnTo,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(userId);
        // 신고 화면에서도 건다(MODERATOR에게는 사용자 화면 권한이 없다).
        String page = ReturnPaths.safe(returnTo, "/admin/users/" + id);
        return forms.submit(user, request, token, Submission.of(page, "커뮤니티 제한을 설정했습니다."), flash, () -> {
            moderation.restrict(user.userId(), id, AdminFormat.parseDateTime(until, "until"), reason,
                    AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/users/{userId}/community-restriction/clear")
    String clearRestriction(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable String userId,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String returnTo,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(userId);
        String page = ReturnPaths.safe(returnTo, "/admin/users/" + id);
        return forms.submit(user, request, token, Submission.of(page, "커뮤니티 제한을 해제했습니다."), flash, () -> {
            moderation.clearRestriction(user.userId(), id, reason, AdminForms.requestId(request));
            return page;
        });
    }
}
