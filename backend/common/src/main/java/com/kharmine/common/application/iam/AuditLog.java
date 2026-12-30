package com.kharmine.common.application.iam;

import com.kharmine.common.application.iam.AuditLogStore.AuditEntry;
import com.kharmine.common.application.iam.AuditLogStore.Outcome;
import com.kharmine.common.application.support.Ids;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 감사 로그 기록. 성공은 업무 변경과 같은 트랜잭션에, 거부는 별도 트랜잭션에 남긴다(업무가 롤백돼도 남도록). */
@Component
public class AuditLog {

    private final AuditLogStore store;
    private final Ids ids;
    private final Clock clock;

    public AuditLog(AuditLogStore store, Ids ids, Clock clock) {
        this.store = store;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void success(
            UUID actorUserId,
            String action,
            String targetType,
            String targetId,
            String reason,
            String requestId,
            Map<String, Object> before,
            Map<String, Object> after) {
        store.append(new AuditEntry(
                ids.next(), clock.instant(), actorUserId, null, action, targetType, targetId,
                Outcome.SUCCESS, reason, requestId, before, after));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void denied(
            UUID actorUserId, String action, String targetType, String targetId, String reason, String requestId) {
        store.append(new AuditEntry(
                ids.next(), clock.instant(), actorUserId, null, action, targetType, targetId,
                Outcome.DENIED, reason, requestId, null, null));
    }

    /** 운영자가 한 변경 (ADR 0039). 작업자를 운영자 계정으로 남긴다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void operatorSuccess(
            UUID operatorId,
            String action,
            String targetType,
            String targetId,
            String reason,
            String requestId,
            Map<String, Object> before,
            Map<String, Object> after) {
        store.append(new AuditEntry(
                ids.next(), clock.instant(), null, operatorId, action, targetType, targetId,
                Outcome.SUCCESS, reason, requestId, before, after));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void operatorDenied(
            UUID operatorId, String action, String targetType, String targetId, String reason, String requestId) {
        store.append(new AuditEntry(
                ids.next(), clock.instant(), null, operatorId, action, targetType, targetId,
                Outcome.DENIED, reason, requestId, null, null));
    }
}
