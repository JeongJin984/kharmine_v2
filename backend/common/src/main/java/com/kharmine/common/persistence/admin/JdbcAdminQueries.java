package com.kharmine.common.persistence.admin;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.admin.AdminQueries;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.domain.identity.EmailMasking;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 운영 화면 읽기. 계좌·원장 테이블에서는 개수와 마지막 입력 시각만 읽고 금액·종목·수량은 읽지 않는다(INV-02).
 * 목록은 OFFSET 페이지(쪽당 최대 100행)이고 전체 COUNT를 하지 않는다. 감사 로그만 keyset이다.
 */
@Repository
class JdbcAdminQueries implements AdminQueries {

    private static final int MAX_PAGE_SIZE = 100;

    private static final String USER_COLUMNS = """
            u.id, u.email, p.nickname, u.created_at, u.account_status, u.last_login_at, u.community_restricted_until,
            (SELECT GROUP_CONCAT(g.code ORDER BY g.code SEPARATOR ',')
               FROM user_group_member m JOIN user_group g ON g.id = m.group_id WHERE m.user_id = u.id) AS group_codes,
            (SELECT GROUP_CONCAT(DISTINCT r.code ORDER BY r.code SEPARATOR ',')
               FROM user_group_member m JOIN group_role gr ON gr.group_id = m.group_id
               JOIN iam_role r ON r.id = gr.role_id WHERE m.user_id = u.id) AS role_codes,
            (SELECT COUNT(*) FROM asset_account a WHERE a.owner_user_id = u.id) AS account_count,
            (SELECT MAX(e.updated_at) FROM ledger_entry e WHERE e.owner_user_id = u.id) AS last_entry_at
            """;

    private final JdbcClient jdbc;

    JdbcAdminQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // --- 사용자 ---

    @Override
    public Page<UserRow> users(UserFilter filter, int page, int size) {
        int limit = clamp(size);
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (filter.status() != null) {
            where.append(" AND u.account_status = ?");
            params.add(filter.status().name());
        }
        if (filter.groupCode() != null) {
            where.append("""
                     AND EXISTS (SELECT 1 FROM user_group_member m JOIN user_group g ON g.id = m.group_id
                                 WHERE m.user_id = u.id AND g.code = ?)""");
            params.add(filter.groupCode());
        }
        if (filter.emailNormalized() != null) {
            where.append(" AND u.email_normalized = ?");
            params.add(filter.emailNormalized());
        }
        if (filter.nicknamePrefix() != null) {
            where.append(" AND u.nickname_normalized LIKE ? ESCAPE '!'");
            params.add(likePrefix(filter.nicknamePrefix()));
        }
        params.add(limit + 1);
        params.add((Math.max(page, 1) - 1) * limit);
        List<UserRow> rows = jdbc.sql("SELECT " + USER_COLUMNS
                        + " FROM app_user u JOIN public_profile p ON p.user_id = u.id" + where
                        + " ORDER BY u.created_at DESC, u.id DESC LIMIT ? OFFSET ?")
                .params(params)
                .query(JdbcAdminQueries::mapUser)
                .list();
        return page(rows, page, limit);
    }

    @Override
    public Optional<UserRow> user(UUID userId) {
        return jdbc.sql("SELECT " + USER_COLUMNS
                        + " FROM app_user u JOIN public_profile p ON p.user_id = u.id WHERE u.id = ?")
                .param(bytes(userId))
                .query(JdbcAdminQueries::mapUser)
                .optional();
    }

    @Override
    public List<GroupMembership> groupsOf(UUID userId) {
        return jdbc.sql("""
                        SELECT g.id, g.code, g.name, g.built_in FROM user_group_member m
                        JOIN user_group g ON g.id = m.group_id WHERE m.user_id = ? ORDER BY g.code
                        """)
                .param(bytes(userId))
                .query((rs, n) -> new GroupMembership(
                        uuid(rs, "id"), rs.getString("code"), rs.getString("name"), rs.getBoolean("built_in")))
                .list();
    }

    private static UserRow mapUser(ResultSet rs, int rowNum) throws SQLException {
        return new UserRow(
                uuid(rs, "id"),
                EmailMasking.mask(rs.getString("email")),
                rs.getString("nickname"),
                instant(rs, "created_at"),
                AccountStatus.valueOf(rs.getString("account_status")),
                split(rs.getString("group_codes")),
                split(rs.getString("role_codes")),
                instant(rs, "last_login_at"),
                rs.getInt("account_count"),
                instant(rs, "last_entry_at"),
                instant(rs, "community_restricted_until"));
    }

    // --- 세션 ---

    private static final String LIVE_SESSIONS = """
             FROM user_session_activity a
             JOIN SPRING_SESSION s ON s.SESSION_ID = a.framework_session_ref
             JOIN public_profile p ON p.user_id = a.user_id
             WHERE a.absolute_expires_at > ? AND s.EXPIRY_TIME > ? AND a.last_seen_at >= ?
            """;

    @Override
    public Page<SessionRow> sessions(Instant now, Instant activeSince, int page, int size) {
        int limit = clamp(size);
        List<SessionRow> rows = jdbc.sql("""
                        SELECT a.management_id, a.user_id, p.nickname, a.authenticated_at, a.last_seen_at,
                               a.absolute_expires_at, a.masked_ip, a.user_agent_summary
                        """ + LIVE_SESSIONS + """
                         ORDER BY p.nickname, a.user_id, a.last_seen_at DESC, a.management_id
                         LIMIT ? OFFSET ?
                        """)
                .params(utc(now), now.toEpochMilli(), utc(since(activeSince)), limit + 1, (Math.max(page, 1) - 1) * limit)
                .query((rs, n) -> new SessionRow(
                        uuid(rs, "management_id"),
                        uuid(rs, "user_id"),
                        rs.getString("nickname"),
                        instant(rs, "authenticated_at"),
                        instant(rs, "last_seen_at"),
                        instant(rs, "absolute_expires_at"),
                        rs.getString("masked_ip"),
                        rs.getString("user_agent_summary")))
                .list();
        return page(rows, page, limit);
    }

    @Override
    public int countOnlineUsers(Instant now, Instant activeSince) {
        return jdbc.sql("SELECT COUNT(DISTINCT a.user_id)" + LIVE_SESSIONS)
                .params(utc(now), now.toEpochMilli(), utc(since(activeSince)))
                .query(Integer.class)
                .single();
    }

    private static Instant since(Instant activeSince) {
        return activeSince == null ? Instant.EPOCH : activeSince;
    }

    // --- 커뮤니티 신고 ---

    private static final String REPORT_COLUMNS = """
            SELECT r.id, r.target_type, r.target_id, r.reason_code, r.description, r.status, r.created_at,
                   r.resolution_reason, rp.nickname AS reporter_nickname,
                   COALESCE(vo.name, vp.nickname) AS resolver_nickname
            FROM community_report r
            JOIN public_profile rp ON rp.user_id = r.reporter_user_id
            LEFT JOIN public_profile vp ON vp.user_id = r.resolved_by
            LEFT JOIN operator_account vo ON vo.id = r.resolved_by_operator_id
            """;

    @Override
    public Page<ReportRow> reports(String status, int page, int size) {
        int limit = clamp(size);
        List<ReportRow> rows = status == null
                ? jdbc.sql(REPORT_COLUMNS + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?")
                        .params(limit + 1, (Math.max(page, 1) - 1) * limit)
                        .query(JdbcAdminQueries::mapReport)
                        .list()
                : jdbc.sql(REPORT_COLUMNS + " WHERE r.status = ? ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?")
                        .params(status, limit + 1, (Math.max(page, 1) - 1) * limit)
                        .query(JdbcAdminQueries::mapReport)
                        .list();
        return page(rows, page, limit);
    }

    @Override
    public Optional<ReportRow> report(UUID reportId) {
        return jdbc.sql(REPORT_COLUMNS + " WHERE r.id = ?")
                .param(bytes(reportId))
                .query(JdbcAdminQueries::mapReport)
                .optional();
    }

    @Override
    public int countOpenReports() {
        return jdbc.sql("SELECT COUNT(*) FROM community_report WHERE status = 'OPEN'").query(Integer.class).single();
    }

    private static ReportRow mapReport(ResultSet rs, int rowNum) throws SQLException {
        return new ReportRow(
                uuid(rs, "id"),
                rs.getString("target_type"),
                uuid(rs, "target_id"),
                rs.getString("reason_code"),
                rs.getString("description"),
                rs.getString("status"),
                instant(rs, "created_at"),
                rs.getString("reporter_nickname"),
                rs.getString("resolver_nickname"),
                rs.getString("resolution_reason"));
    }

    @Override
    public Optional<ReportedContent> reportedContent(String targetType, UUID targetId) {
        if ("POST".equals(targetType)) {
            return jdbc.sql("""
                            SELECT c.id, c.title, c.body_markdown, c.status, c.created_at, c.author_user_id, p.nickname,
                                   u.community_restricted_until
                            FROM community_post c
                            JOIN public_profile p ON p.user_id = c.author_user_id
                            JOIN app_user u ON u.id = c.author_user_id
                            WHERE c.id = ?
                            """)
                    .param(bytes(targetId))
                    .query((rs, n) -> new ReportedContent(
                            "POST", uuid(rs, "id"), uuid(rs, "id"), rs.getString("title"),
                            bodyUnlessDeleted(rs), rs.getString("status"), rs.getString("nickname"),
                            uuid(rs, "author_user_id"), instant(rs, "created_at"),
                            instant(rs, "community_restricted_until")))
                    .optional();
        }
        return jdbc.sql("""
                        SELECT c.id, c.post_id, t.title, c.body_markdown, c.status, c.created_at, c.author_user_id,
                               p.nickname, u.community_restricted_until
                        FROM community_comment c
                        JOIN community_post t ON t.id = c.post_id
                        JOIN public_profile p ON p.user_id = c.author_user_id
                        JOIN app_user u ON u.id = c.author_user_id
                        WHERE c.id = ?
                        """)
                .param(bytes(targetId))
                .query((rs, n) -> new ReportedContent(
                        "COMMENT", uuid(rs, "id"), uuid(rs, "post_id"), rs.getString("title"),
                        bodyUnlessDeleted(rs), rs.getString("status"), rs.getString("nickname"),
                        uuid(rs, "author_user_id"), instant(rs, "created_at"),
                        instant(rs, "community_restricted_until")))
                .optional();
    }

    /** 작성자가 지운 본문은 운영자에게도 보여 주지 않는다. */
    private static String bodyUnlessDeleted(ResultSet rs) throws SQLException {
        return "DELETED".equals(rs.getString("status")) ? null : rs.getString("body_markdown");
    }

    // --- 공개 리포트 ---

    private static final String SHARED_REPORTS = """
            SELECT * FROM (
                SELECT r.id, s.shared, r.hidden_by_operator, IF(s.shared, r.latest_title, NULL) AS title,
                       IF(s.shared, r.latest_summary, NULL) AS summary, r.latest_published_at, r.published_sort_at,
                       r.owner_user_id, p.nickname, u.community_restricted_until
                FROM portfolio_report r
                JOIN LATERAL (SELECT r.visibility = 'PUBLIC' AND r.status = 'ACTIVE'
                                     AND r.latest_revision_no IS NOT NULL AS shared) s
                JOIN public_profile p ON p.user_id = r.owner_user_id
                JOIN app_user u ON u.id = r.owner_user_id
                WHERE r.status <> 'DELETED' AND (s.shared OR r.hidden_by_operator)
            ) x
            """;

    @Override
    public Page<SharedReportRow> sharedReports(boolean hidden, String text, int page, int size) {
        int limit = clamp(size);
        StringBuilder where = new StringBuilder(" WHERE x.hidden_by_operator = ?");
        List<Object> params = new ArrayList<>();
        params.add(hidden);
        if (text != null) {
            // LIKE 특수문자는 글자 그대로 찾는다.
            where.append(" AND (x.title LIKE ? OR x.nickname = ?)");
            params.add("%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            params.add(text);
        }
        params.add(limit + 1);
        params.add((Math.max(page, 1) - 1) * limit);
        List<SharedReportRow> rows = jdbc.sql(SHARED_REPORTS + where
                        + " ORDER BY x.published_sort_at DESC, x.id DESC LIMIT ? OFFSET ?")
                .params(params)
                .query(JdbcAdminQueries::mapSharedReport)
                .list();
        return page(rows, page, limit);
    }

    @Override
    public Optional<SharedReportRow> sharedReport(UUID reportId) {
        return jdbc.sql(SHARED_REPORTS + " WHERE x.id = ?")
                .param(bytes(reportId))
                .query(JdbcAdminQueries::mapSharedReport)
                .optional();
    }

    private static SharedReportRow mapSharedReport(ResultSet rs, int rowNum) throws SQLException {
        return new SharedReportRow(
                uuid(rs, "id"), rs.getString("title"), rs.getString("summary"), rs.getBoolean("shared"),
                rs.getBoolean("hidden_by_operator"), instant(rs, "latest_published_at"), rs.getString("nickname"),
                uuid(rs, "owner_user_id"), instant(rs, "community_restricted_until"));
    }

    // --- 감사 로그 ---

    @Override
    public List<AuditRow> auditLogs(AuditFilter filter, AuditCursor after, int limit) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> params = new ArrayList<>();
        if (filter.action() != null) {
            where.append(" AND l.action = ?");
            params.add(filter.action());
        }
        if (filter.actorUserId() != null) {
            // 작업자는 운영자이거나 회원이다(ADR 0039).
            where.append(" AND (l.actor_operator_id = ? OR l.actor_user_id = ?)");
            params.add(bytes(filter.actorUserId()));
            params.add(bytes(filter.actorUserId()));
        }
        if (filter.targetType() != null) {
            where.append(" AND l.target_type = ?");
            params.add(filter.targetType());
        }
        if (filter.targetId() != null) {
            where.append(" AND l.target_id = ?");
            params.add(filter.targetId());
        }
        if (filter.from() != null) {
            where.append(" AND l.occurred_at >= ?");
            params.add(utc(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" AND l.occurred_at < ?");
            params.add(utc(filter.to()));
        }
        if (after != null) {
            where.append(" AND (l.occurred_at < ? OR (l.occurred_at = ? AND l.id < ?))");
            params.add(utc(after.occurredAt()));
            params.add(utc(after.occurredAt()));
            params.add(bytes(after.id()));
        }
        params.add(clamp(limit));
        return jdbc.sql("""
                        SELECT l.id, l.occurred_at, l.actor_type,
                               COALESCE(l.actor_operator_id, l.actor_user_id) AS actor_user_id,
                               COALESCE(op.name, p.nickname) AS actor_nickname, l.action,
                               l.target_type, l.target_id, l.outcome, l.reason, l.request_id,
                               CAST(l.sanitized_before AS CHAR) AS before_json,
                               CAST(l.sanitized_after AS CHAR) AS after_json
                        FROM audit_log l
                        LEFT JOIN public_profile p ON p.user_id = l.actor_user_id
                        LEFT JOIN operator_account op ON op.id = l.actor_operator_id
                        """ + where + " ORDER BY l.occurred_at DESC, l.id DESC LIMIT ?")
                .params(params)
                .query((rs, n) -> new AuditRow(
                        uuid(rs, "id"),
                        instant(rs, "occurred_at"),
                        rs.getString("actor_type"),
                        uuid(rs, "actor_user_id"),
                        rs.getString("actor_nickname"),
                        rs.getString("action"),
                        rs.getString("target_type"),
                        rs.getString("target_id"),
                        rs.getString("outcome"),
                        rs.getString("reason"),
                        rs.getString("request_id"),
                        rs.getString("before_json"),
                        rs.getString("after_json")))
                .list();
    }

    // --- 공통 ---

    private static int clamp(int size) {
        return Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
    }

    private static <T> Page<T> page(List<T> rows, int page, int limit) {
        boolean hasNext = rows.size() > limit;
        return new Page<>(hasNext ? rows.subList(0, limit) : rows, Math.max(page, 1), limit, hasNext);
    }

    private static List<String> split(String csv) {
        return csv == null || csv.isEmpty() ? List.of() : Arrays.asList(csv.split(","));
    }

    /** LIKE 특수문자를 막고 앞부분 일치로 만든다. */
    private static String likePrefix(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
}
