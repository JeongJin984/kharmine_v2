package com.kharmine.common.persistence.operator;

import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.application.operator.OperatorSessionStore;
import com.kharmine.common.domain.id.UuidV7;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 운영자 세션 관리 정보와 실제 세션 종료 (ADR 0039). Spring Session JDBC는 요청마다 SPRING_SESSION 행을 읽으므로,
 * 행을 지우면 그 세션의 다음 요청부터 바로 끊긴다. 회원 세션 표(user_session_activity)는 건드리지 않는다.
 */
@Repository
class JdbcOperatorSessionStore implements OperatorSessionStore {

    private final JdbcClient jdbc;

    JdbcOperatorSessionStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(SessionActivity activity) {
        jdbc.sql("""
                        INSERT INTO operator_session_activity (management_id, framework_session_ref, operator_id,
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
    public void touch(String frameworkSessionRef, Instant now) {
        jdbc.sql("""
                        UPDATE operator_session_activity SET last_seen_at = ?
                        WHERE framework_session_ref = ? AND last_seen_at < ?
                        """)
                .params(utc(now), frameworkSessionRef, utc(now.minusSeconds(60)))
                .update();
    }

    @Override
    public void terminateByFrameworkRef(String frameworkSessionRef) {
        // 운영자 세션으로 기록된 것만 지운다. 회원 세션 ID를 넣어도 회원 세션은 끊기지 않는다.
        jdbc.sql("""
                        DELETE FROM SPRING_SESSION WHERE SESSION_ID IN (
                            SELECT ref FROM (
                                SELECT framework_session_ref AS ref FROM operator_session_activity
                                WHERE framework_session_ref = ?
                            ) AS refs)
                        """)
                .param(frameworkSessionRef)
                .update();
        jdbc.sql("DELETE FROM operator_session_activity WHERE framework_session_ref = ?")
                .param(frameworkSessionRef)
                .update();
    }

    @Override
    public int terminateAllOfOperator(UUID operatorId, String exceptFrameworkRef) {
        byte[] operator = UuidV7.toBytes(operatorId);
        // 비교에서 빠지지 않도록, 남길 세션이 없으면 어떤 세션 ID와도 같지 않은 값을 쓴다.
        String keep = exceptFrameworkRef == null ? "" : exceptFrameworkRef;
        int deleted = jdbc.sql("""
                        DELETE FROM SPRING_SESSION WHERE SESSION_ID <> ? AND SESSION_ID IN (
                            SELECT ref FROM (
                                SELECT framework_session_ref AS ref FROM operator_session_activity
                                WHERE operator_id = ?
                            ) AS refs)
                        """)
                .params(keep, operator)
                .update();
        jdbc.sql("DELETE FROM operator_session_activity WHERE operator_id = ? AND framework_session_ref <> ?")
                .params(operator, keep)
                .update();
        return deleted;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
