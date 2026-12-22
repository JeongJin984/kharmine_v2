package com.kharmine.admin.web;

import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.security.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Set;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 운영 현황 첫 화면과 403 화면. 메뉴는 보유 권한에 따라 서버에서 고른다(서버 접근 규칙과 같은 권한 기준, admin SPEC A7).
 * 각 메뉴의 화면은 M5에서 추가한다.
 */
@Controller
class AdminHomeController {

    /** 메뉴 한 줄: 이름과, 볼 수 있는 권한. */
    record Area(String name, String permission) {
    }

    static final List<Area> AREAS = List.of(
            new Area("작업·스케줄·시세 현황", Permissions.BATCH_READ),
            new Area("신고 처리", Permissions.COMMUNITY_MODERATE),
            new Area("사용자", Permissions.USER_READ),
            new Area("활성 세션", Permissions.SESSION_READ_ANY),
            new Area("그룹·역할", Permissions.IAM_MANAGE),
            new Area("감사 로그", Permissions.AUDIT_READ));

    private final AccountService accounts;

    AdminHomeController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping({"/admin", "/admin/"})
    String home(@AuthenticationPrincipal AuthenticatedUser user, Model model) {
        var profile = accounts.profile(user.userId());
        Set<String> permissions = profile.permissions();
        model.addAttribute("nickname", profile.account().nickname());
        model.addAttribute(
                "areas",
                AREAS.stream().filter(area -> permissions.contains(area.permission())).map(Area::name).toList());
        return "admin/home";
    }

    // 거부된 요청이 POST여도 같은 화면으로 forward되므로 메서드를 가리지 않는다.
    @RequestMapping(AdminPaths.FORBIDDEN)
    String forbidden(HttpServletRequest request, Model model) {
        Object code = request.getAttribute(AdminPaths.ERROR_CODE_ATTRIBUTE);
        model.addAttribute("errorCode", code instanceof String value ? value : "FORBIDDEN");
        return "admin/forbidden";
    }
}
