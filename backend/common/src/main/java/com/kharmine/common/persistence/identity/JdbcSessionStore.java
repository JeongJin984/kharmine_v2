package com.kharmine.common.persistence.identity;

import com.kharmine.common.application.identity.SessionStore;
import com.kharmine.common.domain.id.UuidV7;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 세션 관리 정보와 실제 세션 종료. Spring Session JDBC는 요청마다 SPRING_SESSION 행을 읽으므로,
 * 행을 지우면 그 세션의 다음 요청부터 바로 끊긴다. api·admin·worker 어디서든 같은 방식으로 끊을 수 있다.
 */
@Repository
class JdbcSessionStore implements SessionStore {

    private static final String COLUMNS = """
            a.management_id, a.framework_session_ref, a.user_id, a.authenticated_at, a.last_seen_at,
            a.absolute_expires_at, a.masked_ip, a.user_agent_summary
            """;

    private final JdbcClient jdbc;

    JdbcSessionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(SessionActivity activity) {
        jdbc.sql("""
                        INSERT INTO user_session_activity (management_id, framework_session_ref, user_id,
                            authenticated_at, last_seen_at, absolute_expires_at, masked_ip, user_agent_summary)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(UuidV7.toBytes(activity.managementId()), activity.frameworkSessionRef(),
                        UuidV7.toBytes(activity.userId()), utc(activity.authenticatedAt()),
                        utc(activity.lastSeenAt()), utc(activity.absoluteExpiresAt()), activity.maskedIp(),
                        activity.userAgentSummary())
                .update();
    }

    @Override
    public List<SessionActivity> findActiveByUser(UUID userId, Instant now) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM user_session_activity a
                        JOIN SPRING_SESSION s ON s.SESSION_ID = a.framework_session_ref
                        WHERE a.user_id = ? AND a.absolute_expires_at > ? AND s.EXPIRY_TIME > ?
                        ORDER BY a.authenticated_at DESC, a.management_id DESC
                        """)
                .params(UuidV7.toBytes(userId), utc(now), now.toEpochMilli())
                .query(JdbcSessionStore::map)
                .list();
    }

    @Override
    public Optional<SessionActivity> findByManagementId(UUID managementId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM user_session_activity a WHERE a.management_id = ?")
                .param(UuidV7.toBytes(managementId))
                .query(JdbcSessionStore::map)
                .optional();
    }

    @Override
    public void touch(String frameworkSessionRef, Instant now) {
        jdbc.sql("""
                        UPDATE user_session_activity SET last_seen_at = ?
                        WHERE framework_session_ref = ? AND last_seen_at < ?
                        """)
                .params(utc(now), frameworkSessionRef, utc(now.minusSeconds(60)))
                .update();
    }

    @Override
    public void terminateByFrameworkRef(String frameworkSessionRef) {
        jdbc.sql("DELETE FROM SPRING_SESSION WHERE SESSION_ID = ?").param(frameworkSessionRef).update();
        jdbc.sql("DELETE FROM user_session_activity WHERE framework_session_ref = ?")
                .param(frameworkSessionRef)
                .update();
    }

    @Override
    public int terminateAllOfUser(UUID userId, String exceptFrameworkRef) {
        byte[] user = UuidV7.toBytes(userId);
        // 비교에서 빠지지 않도록, 남길 세션이 없으면 어떤 세션 ID와도 같지 않은 값을 쓴다.
        String keep = exceptFrameworkRef == null ? "" : exceptFrameworkRef;
        // 관리 정보로 찾은 세션과, Spring Session이 색인한 사용자 이름으로 찾은 세션을 모두 지운다.
        int byActivity = jdbc.sql("""
                        DELETE FROM SPRING_SESSION WHERE SESSION_ID <> ? AND SESSION_ID IN (
                            SELECT ref FROM (
                                SELECT framework_session_ref AS ref FROM user_session_activity WHERE user_id = ?
                            ) AS refs)
                        """)
                .params(keep, user)
                .update();
        int byPrincipal = jdbc.sql("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ? AND SESSION_ID <> ?")
                .params(userId.toString(), keep)
                .update();
        jdbc.sql("DELETE FROM user_session_activity WHERE user_id = ? AND framework_session_ref <> ?")
                .params(user, keep)
                .update();
        return byActivity + byPrincipal;
    }

    private static SessionActivity map(ResultSet rs, int rowNum) throws SQLException {
        return new SessionActivity(
                UuidV7.fromBytes(rs.getBytes("management_id")),
                rs.getString("framework_session_ref"),
                UuidV7.fromBytes(rs.getBytes("user_id")),
                instant(rs, "authenticated_at"),
                instant(rs, "last_seen_at"),
                instant(rs, "absolute_expires_at"),
                rs.getString("masked_ip"),
                rs.getString("user_agent_summary"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
