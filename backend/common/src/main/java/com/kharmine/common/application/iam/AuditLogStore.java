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

    /** 작업자는 회원({@code actorUserId})이거나 운영자({@code actorOperatorId})다. 둘 다 null이면 SYSTEM. */
    record AuditEntry(
            UUID id,
            Instant occurredAt,
            UUID actorUserId,
            UUID actorOperatorId,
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
