package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.admin.web.support.ReturnPaths;
import com.kharmine.common.application.admin.AdminDirectory;
import com.kharmine.common.application.iam.IamAdminService;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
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
 * 활성 세션 (admin WEB 2.3, SPEC A3). "로그인돼 있음"(유효 세션)과 "온라인"(최근 5분 활동)을 구분한다. 세션은 관리용
 * ID로만 다루고 세션 원래 ID는 화면에 내지 않는다. IP는 가린 값, 기기는 요약만.
 */
@Controller
class SessionAdminController {

    private final AdminDirectory directory;
    private final IamAdminService iamAdmin;
    private final AdminForms forms;

    SessionAdminController(AdminDirectory directory, IamAdminService iamAdmin, AdminForms forms) {
        this.directory = directory;
        this.iamAdmin = iamAdmin;
        this.forms = forms;
    }

    @GetMapping("/admin/sessions")
    String list(@RequestParam(required = false) String online, @RequestParam(required = false) String page, Model model) {
        boolean onlineOnly = "true".equals(online);
        model.addAttribute("sessions", directory.sessions(onlineOnly, AdminIds.page(page)));
        model.addAttribute("onlineOnly", onlineOnly);
        model.addAttribute("onlineUsers", directory.onlineUsers());
        model.addAttribute("onlineCutoffMinutes", AdminDirectory.ONLINE_WINDOW.toMinutes());
        return "admin/sessions";
    }

    @PostMapping("/admin/sessions/{sessionManagementId}/revoke")
    String revoke(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String sessionManagementId,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String returnTo,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(sessionManagementId);
        String page = ReturnPaths.safe(returnTo, "/admin/sessions");
        return forms.submit(user, request, token, Submission.of(page, "세션을 종료했습니다."), flash, () -> {
            iamAdmin.revokeSession(user.operatorId(), id, reason, AdminForms.requestId(request));
            return page;
        });
    }
}
