package com.kharmine.common.application.operator;

import com.kharmine.common.application.iam.IamStore;
import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.identity.AccountStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 운영자의 매 요청 상태·권한 확인과 세션 열기·닫기 (admin SPEC A1, ADR 0039). */
@Service
public class OperatorService {

    /** 요청 한 건을 처리하는 동안의 운영자 상태와 권한. */
    public record CurrentOperator(UUID operatorId, String name, Set<String> permissions) {
    }

    private final OperatorAccountStore operators;
    private final OperatorSessionStore sessions;
    private final IamStore iam;
    private final Ids ids;
    private final Clock clock;
    private final Duration absoluteTimeout;

    public OperatorService(
            OperatorAccountStore operators,
            OperatorSessionStore sessions,
            IamStore iam,
            Ids ids,
            Clock clock,
            @Value("${kharmine.auth.session-absolute-timeout:12h}") Duration absoluteTimeout) {
        this.operators = operators;
        this.sessions = sessions;
        this.iam = iam;
        this.ids = ids;
        this.clock = clock;
        this.absoluteTimeout = absoluteTimeout;
    }

    /** ACTIVE가 아니면 비어 있다. 정지 상태가 권한보다 우선한다. */
    @Transactional(readOnly = true)
    public Optional<CurrentOperator> current(UUID operatorId) {
        return operators.findById(operatorId)
                .filter(account -> account.status() == AccountStatus.ACTIVE)
                .map(account -> new CurrentOperator(
                        account.id(), account.name(), iam.permissionsOfOperator(account.id())));
    }

    @Transactional
    public SessionActivity openSession(
            UUID operatorId, String frameworkSessionRef, String maskedIp, String userAgentSummary) {
        Instant now = clock.instant();
        SessionActivity activity = new SessionActivity(
                ids.next(), frameworkSessionRef, operatorId, now, now, now.plus(absoluteTimeout), maskedIp,
                userAgentSummary);
        sessions.record(activity);
        return activity;
    }

    @Transactional
    public void touchSession(String frameworkSessionRef) {
        sessions.touch(frameworkSessionRef, clock.instant());
    }

    @Transactional
    public void closeSession(String frameworkSessionRef) {
        sessions.terminateByFrameworkRef(frameworkSessionRef);
    }
}
