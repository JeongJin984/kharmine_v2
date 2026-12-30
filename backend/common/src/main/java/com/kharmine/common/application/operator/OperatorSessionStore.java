package com.kharmine.common.application.operator;

import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import java.time.Instant;
import java.util.UUID;

/**
 * 운영자 세션 관리 정보와 실제 세션 종료 (ADR 0039). {@link SessionActivity}의 {@code userId} 자리에 운영자 ID가 온다.
 * 회원 세션 저장소와 표가 다르다.
 */
public interface OperatorSessionStore {

    void record(SessionActivity activity);

    /** last_seen_at을 분당 최대 1회만 갱신한다. */
    void touch(String frameworkSessionRef, Instant now);

    void terminateByFrameworkRef(String frameworkSessionRef);

    /** 그 운영자의 세션을 모두 끊는다. {@code exceptFrameworkRef}가 있으면 그 세션만 남긴다. */
    int terminateAllOfOperator(UUID operatorId, String exceptFrameworkRef);
}
