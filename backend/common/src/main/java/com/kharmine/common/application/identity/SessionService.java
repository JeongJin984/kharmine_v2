package com.kharmine.common.application.identity;

import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 본인 세션 조회·종료 (AUTH-05). 남의 세션 ID는 없는 것과 같게 404로 답한다 (SPEC 11장). */
@Service
public class SessionService {

    private final SessionStore sessions;
    private final Ids ids;
    private final Clock clock;
    private final Duration absoluteTimeout;

    public SessionService(
            SessionStore sessions,
            Ids ids,
            Clock clock,
            @Value("${kharmine.auth.session-absolute-timeout:12h}") Duration absoluteTimeout) {
        this.sessions = sessions;
        this.ids = ids;
        this.clock = clock;
        this.absoluteTimeout = absoluteTimeout;
    }

    @Transactional
    public SessionActivity open(UUID userId, String frameworkSessionRef, String maskedIp, String userAgentSummary) {
        Instant now = clock.instant();
        SessionActivity activity = new SessionActivity(
                ids.next(), frameworkSessionRef, userId, now, now, now.plus(absoluteTimeout), maskedIp,
                userAgentSummary);
        sessions.record(activity);
        return activity;
    }

    @Transactional(readOnly = true)
    public List<SessionActivity> listOwn(UUID userId) {
        return sessions.findActiveByUser(userId, clock.instant());
    }

    @Transactional
    public void touch(String frameworkSessionRef) {
        sessions.touch(frameworkSessionRef, clock.instant());
    }

    @Transactional
    public void terminateOwn(UUID userId, UUID managementId) {
        SessionActivity activity = sessions.findByManagementId(managementId)
                .filter(found -> found.userId().equals(userId))
                .orElseThrow(() -> new DomainException(
                        ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
        sessions.terminateByFrameworkRef(activity.frameworkSessionRef());
    }

    @Transactional
    public void terminateOthers(UUID userId, String currentFrameworkSessionRef) {
        sessions.terminateAllOfUser(userId, currentFrameworkSessionRef);
    }

    @Transactional
    public void close(String frameworkSessionRef) {
        sessions.terminateByFrameworkRef(frameworkSessionRef);
    }
}
