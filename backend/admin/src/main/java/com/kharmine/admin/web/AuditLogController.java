package com.kharmine.admin.web;

import com.kharmine.admin.web.support.AdminFormat;
import com.kharmine.common.application.admin.AdminDirectory;
import com.kharmine.common.application.admin.AdminQueries.AuditCursor;
import com.kharmine.common.application.admin.AdminQueries.AuditFilter;
import com.kharmine.common.application.admin.AdminQueries.AuditRow;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * 감사 로그 (admin WEB 2.5, SPEC A4). 최신순, 다음 쪽은 keyset 커서. 전후 값은 저장할 때 이미 가린 요약만 있다.
 * 필터를 바꾸면 커서는 버린다(필터 링크에 커서를 넣지 않는다).
 */
@Controller
class AuditLogController {

    static final int LIMIT = 50;

    private final AdminDirectory directory;

    AuditLogController(AdminDirectory directory) {
        this.directory = directory;
    }

    @GetMapping("/admin/audit-logs")
    String list(
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actor,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) String targetId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String cursor,
            Model model) {
        AuditFilter filter = new AuditFilter(
                blankToNull(action), uuidOrNull(actor), blankToNull(targetType), blankToNull(targetId),
                AdminFormat.parseDate(from, false), AdminFormat.parseDate(to, true));
        List<AuditRow> rows = directory.auditLogs(filter, decode(cursor), LIMIT + 1);
        boolean hasNext = rows.size() > LIMIT;
        List<AuditRow> shown = hasNext ? rows.subList(0, LIMIT) : rows;
        model.addAttribute("logs", shown);
        model.addAttribute("nextCursor", hasNext ? encode(shown.get(shown.size() - 1)) : null);
        model.addAttribute("firstPage", cursor == null || cursor.isBlank());
        model.addAttribute("filter", new FilterForm(
                nullToBlank(action), nullToBlank(actor), nullToBlank(targetType), nullToBlank(targetId),
                nullToBlank(from), nullToBlank(to)));
        return "admin/audit-logs";
    }

    /** 폼에 다시 채울 값. */
    record FilterForm(String action, String actor, String targetType, String targetId, String from, String to) {
    }

    private static String encode(AuditRow row) {
        String raw = row.occurredAt().toEpochMilli() + ":" + row.occurredAt().getNano() + ":" + row.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static AuditCursor decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":");
            Instant at = Instant.ofEpochSecond(Math.floorDiv(Long.parseLong(parts[0]), 1000), Integer.parseInt(parts[1]));
            return new AuditCursor(at, UUID.fromString(parts[2]));
        } catch (RuntimeException e) {
            // 망가진 커서는 첫 쪽으로 본다.
            return null;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String nullToBlank(String value) {
        return value == null ? "" : value;
    }

    private static UUID uuidOrNull(String value) {
        try {
            return value == null || value.isBlank() ? null : UUID.fromString(value.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
