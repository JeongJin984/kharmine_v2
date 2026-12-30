package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.application.identity.PasswordLinks;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 운영자 계정 목록·상세, 만들기·비밀번호 설정 링크, 정지·해제, 2단계 인증 초기화 (admin WEB 2.2, SPEC A9, ADR 0039).
 * 운영자 계정은 관리자 페이지에만 로그인하고 서비스 회원 계정과 별개다. 모든 화면은 {@code iam:manage}가 필요하다.
 * 권한(그룹 소속)은 그룹 화면에서 바꾼다.
 */
@Controller
class OperatorAdminController {

    private final IamAdminService iamAdmin;
    private final AdminForms forms;
    private final String publicOrigin;

    OperatorAdminController(
            IamAdminService iamAdmin, AdminForms forms,
            @Value("${APP_PUBLIC_ORIGIN:http://localhost:8088}") String publicOrigin) {
        this.iamAdmin = iamAdmin;
        this.forms = forms;
        this.publicOrigin = publicOrigin;
    }

    @GetMapping("/admin/operators")
    String list(Model model) {
        model.addAttribute("operators", iamAdmin.operators());
        return "admin/operators";
    }

    @GetMapping("/admin/operators/new")
    String newOperator() {
        return "admin/operator-new";
    }

    /**
     * 운영자 계정을 만들고 비밀번호 설정 링크를 한 번 보여 준다. 링크는 이 응답에만 있다.
     * 리다이렉트하면 세션(DB)에 평문으로 남으므로 바로 그린다.
     */
    @PostMapping("/admin/operators")
    String create(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String email,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash,
            Model model) {
        return forms.submitShowingOnce(user, request, token, Submission.reauthenticated("/admin/operators/new", ""),
                flash,
                () -> iamAdmin.createOperator(user.operatorId(), email, name, reason, AdminForms.requestId(request)),
                invited -> showLink(model, invited.operatorId(), invited.token(), true));
    }

    @GetMapping("/admin/operators/{operatorId}")
    String detail(@AuthenticationPrincipal AuthenticatedOperator user, @PathVariable String operatorId, Model model) {
        UUID id = AdminIds.parse(operatorId);
        model.addAttribute("detail", iamAdmin.operator(id));
        model.addAttribute("self", id.equals(user.operatorId()));
        return "admin/operator";
    }

    @PostMapping("/admin/operators/{operatorId}/password-link")
    String issuePasswordLink(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String operatorId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash,
            Model model) {
        UUID id = AdminIds.parse(operatorId);
        return forms.submitShowingOnce(user, request, token, Submission.reauthenticated("/admin/operators/" + id, ""),
                flash,
                () -> iamAdmin.issueOperatorPasswordLink(user.operatorId(), id, reason, AdminForms.requestId(request)),
                linkToken -> showLink(model, id, linkToken, false));
    }

    private String showLink(Model model, UUID operatorId, String linkToken, boolean created) {
        model.addAttribute("passwordLink", PasswordLinks.ofOperator(publicOrigin, linkToken));
        model.addAttribute("operatorId", operatorId);
        model.addAttribute("created", created);
        return "admin/operator-password-link";
    }

    @PostMapping("/admin/operators/{operatorId}/suspend")
    String suspend(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String operatorId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(operatorId);
        String page = "/admin/operators/" + id;
        return forms.submit(user, request, token,
                Submission.reauthenticated(page, "운영자 계정을 정지했습니다. 기존 세션은 끊겼습니다."), flash, () -> {
                    iamAdmin.suspendOperator(user.operatorId(), id, reason, AdminForms.requestId(request));
                    return page;
                });
    }

    @PostMapping("/admin/operators/{operatorId}/unsuspend")
    String unsuspend(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String operatorId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(operatorId);
        String page = "/admin/operators/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page, "정지를 해제했습니다."), flash, () -> {
            iamAdmin.unsuspendOperator(user.operatorId(), id, reason, AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/operators/{operatorId}/mfa-reset")
    String resetMfa(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String operatorId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(operatorId);
        String page = "/admin/operators/" + id;
        return forms.submit(user, request, token,
                Submission.reauthenticated(page, "2단계 인증을 초기화했습니다. 기존 세션은 끊겼습니다."), flash, () -> {
                    iamAdmin.resetMfa(user.operatorId(), id, reason, AdminForms.requestId(request));
                    return page;
                });
    }
}
