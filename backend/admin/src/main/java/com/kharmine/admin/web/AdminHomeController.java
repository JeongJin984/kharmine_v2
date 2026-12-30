package com.kharmine.admin.web;

import com.kharmine.common.application.admin.AdminDirectory;
import com.kharmine.common.application.operator.OperatorService;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import org.springframework.beans.factory.ObjectProvider;
import java.util.List;
import java.util.Set;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 운영 현황 첫 화면과 403 화면. 카드는 보유 권한에 맞는 것만 서버에서 고른다(서버 접근 규칙과 같은 권한 기준,
 * admin SPEC A7). 카드 값은 건수만이고 개인을 추정할 수 있는 수치·금융정보는 없다.
 */
@Controller
class AdminHomeController {

    /** 카드 한 장: 이름, 값, 설명, 이동할 화면. */
    record Card(String label, String value, String note, String href) {
    }

    private final OperatorService operators;
    private final AdminDirectory directory;
    private final ObjectProvider<HomeCards> extraCards;

    AdminHomeController(OperatorService operators, AdminDirectory directory, ObjectProvider<HomeCards> extraCards) {
        this.operators = operators;
        this.directory = directory;
        this.extraCards = extraCards;
    }

    /** 다른 영역(배치·시세)이 현황 카드를 더한다. */
    interface HomeCards {
        List<Card> cards(Set<String> permissions);
    }

    @GetMapping({"/admin", "/admin/"})
    String home(@AuthenticationPrincipal AuthenticatedOperator user, Model model) {
        var profile = operators.current(user.operatorId()).orElseThrow();
        Set<String> permissions = profile.permissions();
        List<Card> cards = new ArrayList<>();
        for (HomeCards extra : extraCards.orderedStream().toList()) {
            cards.addAll(extra.cards(permissions));
        }
        if (permissions.contains(Permissions.COMMUNITY_MODERATE)) {
            cards.add(new Card("처리할 신고", directory.openReports() + "건", "접수 상태 신고", "/admin/community-reports"));
        }
        if (permissions.contains(Permissions.SESSION_READ_ANY)) {
            cards.add(new Card("온라인 사용자", directory.onlineUsers() + "명", "최근 5분 활동", "/admin/sessions?online=true"));
        }
        if (permissions.contains(Permissions.USER_READ)) {
            cards.add(new Card("사용자", "목록", "정지·커뮤니티 제한", "/admin/users"));
        }
        if (permissions.contains(Permissions.IAM_MANAGE)) {
            cards.add(new Card("운영자", "계정", "운영자 계정·2단계 인증", "/admin/operators"));
            cards.add(new Card("권한", "그룹·역할", "멤버·역할 권한 관리", "/admin/groups"));
        }
        if (permissions.contains(Permissions.AUDIT_READ)) {
            cards.add(new Card("감사 로그", "조회", "운영 행위 기록", "/admin/audit-logs"));
        }
        model.addAttribute("nickname", profile.name());
        model.addAttribute("cards", cards);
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
