package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminForms;
import com.kharmine.admin.web.support.AdminForms.Submission;
import com.kharmine.admin.web.support.AdminIds;
import com.kharmine.common.application.jobs.ScheduleAdminService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.security.AuthenticatedOperator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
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
 * 스케줄·시세 설정 (admin WEB 2.6, SPEC A6). 보기는 {@code batch:read}, 바꾸기는 {@code batch:configure} + 재인증 +
 * 사유 + 버전. {@code batch:run}만 있으면 스케줄을 바꿀 수 없다(접근 규칙과 유스케이스가 함께 막는다).
 */
@Controller
class SchedulesController {

    /** 시세 설정(화면 시세 캐시·갱신 버튼 간격)의 폼 경로. 스케줄 행이 아니라 전역 설정 한 행이다. */
    static final String SETTING_PATH = "/admin/schedules/market-data-setting";

    private final ScheduleAdminService schedules;
    private final AdminForms forms;
    private final java.time.Clock clock;

    SchedulesController(ScheduleAdminService schedules, AdminForms forms, java.time.Clock clock) {
        this.schedules = schedules;
        this.forms = forms;
        this.clock = clock;
    }

    @GetMapping("/admin/schedules")
    String list(Model model) {
        var rows = schedules.schedules();
        model.addAttribute("schedules", rows);
        // 다음 실행 예정(켜진 스케줄만). 시각은 각 스케줄의 시간대로 계산한다.
        Map<UUID, java.time.Instant> next = new java.util.HashMap<>();
        java.time.Instant now = clock.instant();
        for (var row : rows) {
            if (row.enabled()) {
                java.time.ZoneId zone = java.time.ZoneId.of(row.timezone());
                java.time.ZonedDateTime today = now.atZone(zone).toLocalDate().atTime(row.localRunTime()).atZone(zone);
                next.put(row.id(), (today.toInstant().isAfter(now) ? today : today.plusDays(1)).toInstant());
            }
        }
        model.addAttribute("nextRuns", next);
        model.addAttribute("setting", schedules.setting());
        model.addAttribute("settingRevisions", schedules.settingRevisions());
        model.addAttribute("limits", Map.of(
                "minTtl", ScheduleAdminService.MIN_CACHE_TTL, "maxTtl", ScheduleAdminService.MAX_CACHE_TTL,
                "minCooldown", ScheduleAdminService.MIN_COOLDOWN, "maxCooldown", ScheduleAdminService.MAX_COOLDOWN));
        return "admin/schedules";
    }

    @GetMapping("/admin/schedules/{scheduleId}")
    String detail(@PathVariable String scheduleId, Model model) {
        model.addAttribute("detail", schedules.schedule(AdminIds.parse(scheduleId)));
        model.addAttribute("minAttempts", ScheduleAdminService.MIN_ATTEMPTS);
        model.addAttribute("maxAttempts", ScheduleAdminService.MAX_ATTEMPTS);
        return "admin/schedule";
    }

    @PostMapping(SETTING_PATH)
    String updateSetting(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String priceCacheTtlSeconds,
            @RequestParam(required = false) String refreshButtonCooldownSeconds,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        return forms.submit(user, request, token, Submission.reauthenticated("/admin/schedules",
                "시세 설정을 바꿨습니다. 이후 요청부터 적용됩니다."), flash, () -> {
                    schedules.updateSetting(user.operatorId(), AdminForms.version(version),
                            number(priceCacheTtlSeconds, "priceCacheTtlSeconds"),
                            number(refreshButtonCooldownSeconds, "refreshButtonCooldownSeconds"), reason,
                            AdminForms.requestId(request));
                    return "/admin/schedules";
                });
    }

    @PostMapping("/admin/schedules/{scheduleId}")
    String update(
            @AuthenticationPrincipal AuthenticatedOperator user,
            @PathVariable String scheduleId,
            @RequestParam(required = false) String version,
            @RequestParam(required = false) String enabled,
            @RequestParam(required = false) String localRunTime,
            @RequestParam(required = false) String maxAttempts,
            @RequestParam(required = false) String reason,
            @RequestParam(name = AdminForms.TOKEN_FIELD, required = false) String token,
            HttpServletRequest request,
            RedirectAttributes flash) {
        UUID id = AdminIds.parse(scheduleId);
        String page = "/admin/schedules/" + id;
        return forms.submit(user, request, token, Submission.reauthenticated(page,
                "스케줄을 바꿨습니다. 이후 회차부터 적용됩니다."), flash, () -> {
                    schedules.updateSchedule(user.operatorId(), id, AdminForms.version(version), "true".equals(enabled),
                            localRunTime, number(maxAttempts, "maxAttempts"), reason, AdminForms.requestId(request));
                    return page;
                });
    }

    private static int number(String value, String field) {
        try {
            return Integer.parseInt(value == null ? "" : value.strip());
        } catch (NumberFormatException e) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "숫자를 입력해 주세요.", Map.of("field", field));
        }
    }
}
