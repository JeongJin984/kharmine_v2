package com.kharmine.common.application.identity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 세션 관리 정보와 실제 세션(Spring Session 행) 종료. */
public interface SessionStore {

    record SessionActivity(
            UUID managementId,
            String frameworkSessionRef,
            UUID userId,
            Instant authenticatedAt,
            Instant lastSeenAt,
            Instant absoluteExpiresAt,
            String maskedIp,
            String userAgentSummary) {
    }

    void record(SessionActivity activity);

    /** 실제 세션이 살아 있고 절대 만료 전인 것만. */
    List<SessionActivity> findActiveByUser(UUID userId, Instant now);

    Optional<SessionActivity> findByManagementId(UUID managementId);

    /** last_seen_at을 분당 최대 1회만 갱신한다. */
    void touch(String frameworkSessionRef, Instant now);

    void terminateByFrameworkRef(String frameworkSessionRef);

    /** 그 사용자의 세션을 모두 끊는다. {@code exceptFrameworkRef}가 있으면 그 세션만 남긴다. */
    int terminateAllOfUser(UUID userId, String exceptFrameworkRef);
}
