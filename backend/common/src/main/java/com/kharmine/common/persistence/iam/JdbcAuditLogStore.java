package com.kharmine.common.persistence.iam;

import com.kharmine.common.application.iam.AuditLogStore;
import com.kharmine.common.domain.id.UuidV7;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** audit_log에 추가만 한다. UPDATE·DELETE 문은 두지 않는다. */
@Repository
class JdbcAuditLogStore implements AuditLogStore {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;

    JdbcAuditLogStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(AuditEntry entry) {
        jdbc.sql("""
                        INSERT INTO audit_log (id, occurred_at, actor_type, actor_user_id, actor_operator_id, action,
                            target_type,
                            target_id, outcome, reason, request_id, sanitized_before, sanitized_after)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(
                        UuidV7.toBytes(entry.id()),
                        LocalDateTime.ofInstant(entry.occurredAt().truncatedTo(java.time.temporal.ChronoUnit.MICROS), ZoneOffset.UTC),
                        entry.actorOperatorId() != null ? "OPERATOR" : entry.actorUserId() != null ? "USER" : "SYSTEM",
                        entry.actorUserId() == null ? null : UuidV7.toBytes(entry.actorUserId()),
                        entry.actorOperatorId() == null ? null : UuidV7.toBytes(entry.actorOperatorId()),
                        entry.action(),
                        entry.targetType(),
                        entry.targetId(),
                        entry.outcome().name(),
                        entry.reason(),
                        entry.requestId(),
                        json(entry.sanitizedBefore()),
                        json(entry.sanitizedAfter()))
                .update();
    }

    private static String json(Map<String, Object> value) {
        return value == null ? null : JSON.writeValueAsString(value);
    }
}
