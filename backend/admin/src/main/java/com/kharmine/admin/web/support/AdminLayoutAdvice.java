package com.kharmine.admin.web.support;

import com.kharmine.admin.security.AdminMfaPolicy;
import com.kharmine.common.application.operator.OperatorService;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.security.AuthenticatedOperator;
import com.kharmine.common.security.Reauthentication;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * 모든 Admin 화면에 공통으로 넣는 값: 작업자, 그룹별 상단 메뉴, 재인증 남은 시간, 새 제출 토큰.
 * 메뉴는 보유 권한으로 서버에서 고른다. 기준 권한은 접근 규칙({@code AdminSecurityConfiguration})과 같다(admin SPEC A7).
 */
@ControllerAdvice(basePackages = "com.kharmine.admin.web")
public class AdminLayoutAdvice {

    /** 메뉴 한 줄. {@code prefix}로 시작하는 경로를 보고 있으면 현재 메뉴로 표시한다. */
    public record MenuItem(String label, String href, String prefix, String permission) {
    }

    public record MenuGroup(String label, List<MenuItem> items) {
    }

    public record Operator(String nickname, List<String> roleSummary, long reauthenticationSecondsLeft) {
    }

    static final Map<String, List<MenuItem>> MENU = menu();

    private static Map<String, List<MenuItem>> menu() {
        Map<String, List<MenuItem>> menu = new LinkedHashMap<>();
        menu.put("운영", List.of(new MenuItem("현황", "/admin", "/admin#home", Permissions.ADMIN_ACCESS)));
        menu.put("시세", List.of(new MenuItem("시세 현황", "/admin/market-data", "/admin/market-data", Permissions.BATCH_READ)));
        menu.put("배치", List.of(
                new MenuItem("작업", "/admin/jobs", "/admin/jobs#list", Permissions.BATCH_READ),
                new MenuItem("수동 실행", "/admin/jobs/new", "/admin/jobs/new", Permissions.BATCH_RUN),
                new MenuItem("스케줄", "/admin/schedules", "/admin/schedules", Permissions.BATCH_READ)));
        menu.put("커뮤니티", List.of(
                new MenuItem("신고", "/admin/community-reports", "/admin/community-reports", Permissions.COMMUNITY_MODERATE),
                new MenuItem("공개 리포트", "/admin/shared-reports", "/admin/shared-reports", Permissions.COMMUNITY_MODERATE)));
        menu.put("사용자", List.of(
                new MenuItem("사용자", "/admin/users", "/admin/users", Permissions.USER_READ),
                new MenuItem("세션", "/admin/sessions", "/admin/sessions", Permissions.SESSION_READ_ANY)));
        menu.put("권한", List.of(
                new MenuItem("운영자", "/admin/operators", "/admin/operators", Permissions.IAM_MANAGE),
                new MenuItem("그룹", "/admin/groups", "/admin/groups", Permissions.IAM_MANAGE),
                new MenuItem("역할", "/admin/roles", "/admin/roles", Permissions.IAM_MANAGE)));
        menu.put("감사", List.of(new MenuItem("감사 로그", "/admin/audit-logs", "/admin/audit-logs", Permissions.AUDIT_READ)));
        return menu;
    }

    private final OperatorService operators;
    private final AdminMfaPolicy mfa;
    private final Clock clock;

    AdminLayoutAdvice(OperatorService operators, AdminMfaPolicy mfa, Clock clock) {
        this.operators = operators;
        this.mfa = mfa;
        this.clock = clock;
    }

    @ModelAttribute
    void layout(HttpServletRequest request, Model model) {
        model.addAttribute(AdminForms.TOKEN_FIELD, AdminForms.newToken());
        model.addAttribute("currentPath", request.getRequestURI());
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedOperator user)) {
            model.addAttribute("menu", List.of());
            return;
        }
        Set<String> permissions = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(java.util.stream.Collectors.toSet());
        model.addAttribute("menu", visibleMenu(permissions, request.getRequestURI()));
        model.addAttribute("permissions", permissions);
        model.addAttribute("mfaRequired", mfa.required());
        String name = operators.current(user.operatorId()).map(OperatorService.CurrentOperator::name).orElse("");
        model.addAttribute("operator", new Operator(
                name, roleSummary(permissions), reauthenticationSecondsLeft(request)));
    }

    /** 메뉴 그룹과 항목. 권한이 없는 항목은 빼고, 빈 그룹도 뺀다. */
    public record VisibleItem(String label, String href, boolean current) {
    }

    public record VisibleGroup(String label, List<VisibleItem> items) {
    }

    static List<VisibleGroup> visibleMenu(Set<String> permissions, String path) {
        List<VisibleGroup> groups = new ArrayList<>();
        MENU.forEach((label, items) -> {
            List<VisibleItem> visible = items.stream()
                    .filter(item -> permissions.contains(item.permission()))
                    .map(item -> new VisibleItem(item.label(), item.href(), isCurrent(item, path)))
                    .toList();
            if (!visible.isEmpty()) {
                groups.add(new VisibleGroup(label, visible));
            }
        });
        return groups;
    }

    private static boolean isCurrent(MenuItem item, String path) {
        return switch (item.prefix()) {
            case "/admin#home" -> path.equals("/admin") || path.equals("/admin/");
            // 작업 목록·상세는 "작업", 수동 실행 폼은 "수동 실행"만 현재 메뉴다.
            case "/admin/jobs#list" -> path.startsWith("/admin/jobs") && !path.startsWith("/admin/jobs/new");
            default -> path.startsWith(item.prefix());
        };
    }

    /** 상단바에 보여 줄 대략적인 역할. 권한 조합에서 읽는다(사용자 정의 역할은 "운영자"로 묶는다). */
    private static List<String> roleSummary(Set<String> permissions) {
        if (permissions.contains(Permissions.IAM_MANAGE)) {
            return List.of("관리자");
        }
        List<String> roles = new ArrayList<>();
        if (permissions.contains(Permissions.BATCH_RUN)) {
            roles.add("배치 운영");
        }
        if (permissions.contains(Permissions.COMMUNITY_MODERATE)) {
            roles.add("커뮤니티 운영");
        }
        return roles.isEmpty() ? List.of("운영자") : roles;
    }

    private long reauthenticationSecondsLeft(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Instant until = session == null ? null : Reauthentication.validUntil(session, clock);
        return until == null ? 0 : Math.max(0, Duration.between(clock.instant(), until).toSeconds());
    }
}
