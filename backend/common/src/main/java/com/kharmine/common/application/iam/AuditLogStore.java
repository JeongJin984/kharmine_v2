package com.kharmine.common.application.iam;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** 감사 로그 추가(추가만 가능). 전후 값은 마스킹한 요약만 넣는다 (admin SPEC A4). */
public interface AuditLogStore {

    enum Outcome {
        SUCCESS,
        DENIED,
        FAILED
    }

    /** {@code actorUserId}가 null이면 SYSTEM. */
    record AuditEntry(
            UUID id,
            Instant occurredAt,
            UUID actorUserId,
            String action,
            String targetType,
            String targetId,
            Outcome outcome,
            String reason,
            String requestId,
            Map<String, Object> sanitizedBefore,
            Map<String, Object> sanitizedAfter) {
    }

    void append(AuditEntry entry);
}
