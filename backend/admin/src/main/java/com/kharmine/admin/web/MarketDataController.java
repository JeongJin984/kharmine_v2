package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.common.application.jobs.ScheduleAdminService;
import com.kharmine.common.application.marketdata.MarketDataAdminService;
import com.kharmine.common.application.marketdata.MarketDataAdminService.MappingAction;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * 시세 현황·지연 종목·매핑 실패 (admin WEB 2.7, SPEC A10). 키·토큰은 어떤 화면에도 나오지 않는다. 사용자별 보유·금액,
 * 보유자 수도 보여 주지 않는다. 매핑 처리는 {@code batch:configure} + 재인증 + 사유.
 */
@Controller
class MarketDataController {

    private final MarketDataAdminService marketData;
    private final ScheduleAdminService schedules;
    private final AdminForms forms;

    MarketDataController(MarketDataAdminService marketData, ScheduleAdminService schedules, AdminForms forms) {
        this.marketData = marketData;
        this.schedules = schedules;
        this.forms = forms;
    }

    @GetMapping("/admin/market-data")
    String status(Model model) {
        model.addAttribute("status", marketData.status());
        model.addAttribute("missed", schedules.missedFirings());
        return "admin/market-data";
    }

    @GetMapping("/admin/market-data/stale")
    String stale(Model model) {
        model.addAttribute("rows", marketData.stale());
        model.addAttribute("limit", MarketDataAdminService.LIST_LIMIT);
        return "admin/market-data-stale";
    }

    @GetMapping("/admin/market-data/unmapped")
    String unmapped(Model model) {
        model.addAttribute("rows", marketData.unmapped());
        model.addAttribute("resolved", marketData.recentlyResolved());
        model.addAttribute("limit", MarketDataAdminService.LIST_LIMIT);
        return "admin/market-data-unmapped";
    }

    @PostMapping("/admin/market-data/mappings")
    String resolve(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String providerInstrumentId,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        String page = "/admin/market-data/unmapped";
        return forms.submit(user, request, token, Submission.reauthenticated(page, "매핑을 처리했습니다."), flash, () -> {
            MappingAction mapping = "UNSUPPORTED".equals(action) ? MappingAction.UNSUPPORTED
                    : "MAP".equals(action) ? MappingAction.MAP : null;
            java.util.UUID id;
            try {
                id = java.util.UUID.fromString(instrumentId == null ? "" : instrumentId.strip());
            } catch (IllegalArgumentException e) {
                throw new com.kharmine.common.domain.error.DomainException(
                        com.kharmine.common.domain.error.ErrorCode.INVALID_REQUEST, "종목 ID 형식이 올바르지 않습니다.");
            }
            marketData.resolveMapping(user.operatorId(), id, mapping, providerInstrumentId, reason,
                    AdminForms.requestId(request));
            return page;
        });
    }
}
