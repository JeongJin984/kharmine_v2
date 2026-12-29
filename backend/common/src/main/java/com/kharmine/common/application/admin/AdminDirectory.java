package com.kharmine.common.application.admin;

import com.kharmine.common.application.admin.AdminQueries.AuditCursor;
import com.kharmine.common.application.admin.AdminQueries.AuditFilter;
import com.kharmine.common.application.admin.AdminQueries.AuditRow;
import com.kharmine.common.application.admin.AdminQueries.GroupMembership;
import com.kharmine.common.application.admin.AdminQueries.Page;
import com.kharmine.common.application.admin.AdminQueries.ReportRow;
import com.kharmine.common.application.admin.AdminQueries.ReportedContent;
import com.kharmine.common.application.admin.AdminQueries.SessionRow;
import com.kharmine.common.application.admin.AdminQueries.SharedReportRow;
import com.kharmine.common.application.admin.AdminQueries.UserFilter;
import com.kharmine.common.application.admin.AdminQueries.UserRow;
import com.kharmine.common.application.identity.SessionStore;
import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영 화면 조회 (admin SPEC A3·A4·A5). 접근 권한은 화면 접근 규칙이 검사한다. 여기서는 검색어를 해석하고 여러 저장소의
 * 결과를 묶기만 한다. 금융정보는 어디에도 없다(INV-02).
 */
@Service
@Transactional(readOnly = true)
public class AdminDirectory {

    /** "온라인" = 최근 5분 안에 활동한 유효 세션이 있는 사용자 (admin SPEC A3). */
    public static final Duration ONLINE_WINDOW = Duration.ofMinutes(5);
    public static final int PAGE_SIZE = 20;
    public static final Set<String> REPORT_STATUSES = Set.of("OPEN", "RESOLVED", "DISMISSED");

    public record UserDetail(UserRow user, List<GroupMembership> groups, List<SessionActivity> sessions, boolean online) {
    }

    public record ReportDetail(ReportRow report, ReportedContent content) {
    }

    private final AdminQueries queries;
    private final SessionStore sessions;
    private final Clock clock;

    public AdminDirectory(AdminQueries queries, SessionStore sessions, Clock clock) {
        this.queries = queries;
        this.sessions = sessions;
        this.clock = clock;
    }

    /**
     * 검색어에 {@code @}가 있으면 이메일 전체가 같은 사용자, 없으면 닉네임이 그 글자로 시작하는 사용자를 찾는다.
     * 검색어는 로그에 남기지 않는다(admin ARCH 1장).
     */
    public Page<UserRow> users(String status, String groupCode, String query, int page) {
        String clean = query == null ? "" : query.strip();
        if (clean.length() > 254) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "검색어가 너무 깁니다.", Map.of("field", "q"));
        }
        String normalized = Normalizer.normalize(clean, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        boolean email = normalized.contains("@");
        UserFilter filter = new UserFilter(
                parseStatus(status),
                groupCode == null || groupCode.isBlank() ? null : groupCode.strip(),
                email ? normalized : null,
                !email && !normalized.isEmpty() ? normalized : null);
        return queries.users(filter, page, PAGE_SIZE);
    }

    public Optional<UserDetail> user(UUID userId) {
        Instant now = clock.instant();
        return queries.user(userId).map(user -> {
            List<SessionActivity> active = sessions.findActiveByUser(userId, now);
            boolean online = active.stream().anyMatch(s -> !s.lastSeenAt().isBefore(now.minus(ONLINE_WINDOW)));
            return new UserDetail(user, queries.groupsOf(userId), active, online);
        });
    }

    public Page<SessionRow> sessions(boolean onlineOnly, int page) {
        Instant now = clock.instant();
        return queries.sessions(now, onlineOnly ? now.minus(ONLINE_WINDOW) : null, page, PAGE_SIZE);
    }

    public int onlineUsers() {
        Instant now = clock.instant();
        return queries.countOnlineUsers(now, now.minus(ONLINE_WINDOW));
    }

    public Page<ReportRow> reports(String status, int page) {
        String filter = status == null || status.isBlank() || "ALL".equals(status) ? null : status;
        if (filter != null && !REPORT_STATUSES.contains(filter)) {
            filter = "OPEN";
        }
        return queries.reports(filter, page, PAGE_SIZE);
    }

    public Optional<ReportDetail> report(UUID reportId) {
        return queries.report(reportId).map(report -> new ReportDetail(
                report, queries.reportedContent(report.targetType(), report.targetId()).orElse(null)));
    }

    /** 공개 리포트. {@code status}가 HIDDEN이면 숨긴 것, 그 밖에는 공개 중인 것. */
    public Page<SharedReportRow> sharedReports(String status, String query, int page) {
        String text = query == null || query.isBlank() ? null : query.strip();
        return queries.sharedReports("HIDDEN".equals(status), text, page, PAGE_SIZE);
    }

    public Optional<SharedReportRow> sharedReport(UUID reportId) {
        return queries.sharedReport(reportId);
    }

    public int openReports() {
        return queries.countOpenReports();
    }

    public List<AuditRow> auditLogs(AuditFilter filter, AuditCursor after, int limit) {
        return queries.auditLogs(filter, after, limit);
    }

    private static AccountStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return AccountStatus.valueOf(status);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
