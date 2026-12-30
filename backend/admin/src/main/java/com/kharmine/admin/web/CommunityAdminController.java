package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.admin.web.support.ReturnPaths;
import com.kharmine.common.application.admin.AdminDirectory;
import com.kharmine.common.application.community.CommunityModerationService;
import com.kharmine.common.application.community.CommunityModerationService.Decision;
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
 * 신고 처리와 글·댓글·공개 리포트 숨김·복구 (admin WEB 2.4, SPEC A5). 운영자는 공개 콘텐츠와 신고 내용만 보고, 내용을 고치지
 * 않는다. 신고자·작성자의 금융정보는 없다.
 */
@Controller
class CommunityAdminController {

    private final AdminDirectory directory;
    private final CommunityModerationService moderation;
    private final AdminForms forms;

    CommunityAdminController(AdminDirectory directory, CommunityModerationService moderation, AdminForms forms) {
        this.directory = directory;
        this.moderation = moderation;
        this.forms = forms;
    }

    @GetMapping("/admin/community-reports")
    String list(@RequestParam(required = false) String status, @RequestParam(required = false) String page, Model model) {
        String shown = status == null ? "OPEN" : status;
        model.addAttribute("reports", directory.reports(shown, AdminIds.page(page)));
        model.addAttribute("status", shown);
        return "admin/community-reports";
    }

    @GetMapping("/admin/community-reports/{reportId}")
    String detail(@PathVariable String reportId, Model model) {
        model.addAttribute("detail", directory.report(AdminIds.parse(reportId)).orElseThrow(AdminIds::notFound));
        return "admin/community-report";
    }

    @PostMapping("/admin/community-reports/{reportId}/resolve")
    String resolve(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String reportId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        return close(user, reportId, Decision.RESOLVED, reason, token, request, flash, "신고를 처리했습니다.");
    }

    @PostMapping("/admin/community-reports/{reportId}/dismiss")
    String dismiss(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String reportId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        return close(user, reportId, Decision.DISMISSED, reason, token, request, flash, "신고를 기각했습니다.");
    }

    private String close(
            AuthenticatedOperator user, String reportId, Decision decision, String reason, String token,
            HttpServletRequest request, RedirectAttributes flash, String message) {
        UUID id = AdminIds.parse(reportId);
        String page = "/admin/community-reports/" + id;
        return forms.submit(user, request, token, Submission.of(page, message), flash, () -> {
            moderation.closeReport(user.operatorId(), id, decision, reason, AdminForms.requestId(request));
            return page;
        });
    }

    @PostMapping("/admin/posts/{postId}/{operation:hide|restore}")
    String post(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String postId,
            @PathVariable String operation,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String returnTo,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(postId);
        boolean hide = "hide".equals(operation);
        String page = ReturnPaths.safe(returnTo, "/admin/community-reports");
        return forms.submit(user, request, token, Submission.of(page, hide ? "글을 숨겼습니다." : "글을 다시 공개했습니다."),
                flash, () -> {
                    if (hide) {
                        moderation.hidePost(user.operatorId(), id, reason, AdminForms.requestId(request));
                    } else {
                        moderation.restorePost(user.operatorId(), id, reason, AdminForms.requestId(request));
                    }
                    return page;
                });
    }

    @PostMapping("/admin/comments/{commentId}/{operation:hide|restore}")
    String comment(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String commentId,
            @PathVariable String operation,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String returnTo,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(commentId);
        boolean hide = "hide".equals(operation);
        String page = ReturnPaths.safe(returnTo, "/admin/community-reports");
        return forms.submit(user, request, token,
                Submission.of(page, hide ? "댓글을 숨겼습니다." : "댓글을 다시 공개했습니다."), flash, () -> {
                    if (hide) {
                        moderation.hideComment(user.operatorId(), id, reason, AdminForms.requestId(request));
                    } else {
                        moderation.restoreComment(user.operatorId(), id, reason, AdminForms.requestId(request));
                    }
                    return page;
                });
    }

    @GetMapping("/admin/shared-reports")
    String sharedReports(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String page,
            Model model) {
        String shown = "HIDDEN".equals(status) ? "HIDDEN" : "SHARED";
        model.addAttribute("reports", directory.sharedReports(shown, q, AdminIds.page(page)));
        model.addAttribute("status", shown);
        model.addAttribute("q", q);
        return "admin/shared-reports";
    }

    @GetMapping("/admin/shared-reports/{reportId}")
    String sharedReport(@PathVariable String reportId, Model model) {
        model.addAttribute("report", directory.sharedReport(AdminIds.parse(reportId)).orElseThrow(AdminIds::notFound));
        return "admin/shared-report";
    }

    @PostMapping("/admin/shared-reports/{reportId}/{operation:hide|restore}")
    String changeSharedReport(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String reportId,
            @PathVariable String operation,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(reportId);
        boolean hide = "hide".equals(operation);
        String page = "/admin/shared-reports/" + id;
        return forms.submit(user, request, token,
                Submission.of(page, hide ? "리포트를 숨겼습니다." : "리포트 숨김을 풀었습니다."), flash, () -> {
                    if (hide) {
                        moderation.hideSharedReport(user.operatorId(), id, reason, AdminForms.requestId(request));
                    } else {
                        moderation.restoreSharedReport(user.operatorId(), id, reason, AdminForms.requestId(request));
                    }
                    return page;
                });
    }
}
