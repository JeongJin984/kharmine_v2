package com.kharmine.common.security;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** 민감 작업 전 최근 재인증 확인. 세션에 마지막 재인증 시각을 두고 5분 동안 유효하다 (admin ARCH 1장). */
public final class Reauthentication {

    public static final Duration VALIDITY = Duration.ofMinutes(5);
    private static final String ATTRIBUTE = "kharmine.reauthenticatedAt";

    private Reauthentication() {
    }

    public static Instant mark(HttpSession session, Clock clock) {
        Instant now = clock.instant();
        session.setAttribute(ATTRIBUTE, now.toEpochMilli());
        return now.plus(VALIDITY);
    }

    public static boolean isRecent(HttpSession session, Clock clock) {
        if (session == null || !(session.getAttribute(ATTRIBUTE) instanceof Long at)) {
            return false;
        }
        Instant now = clock.instant();
        Instant marked = Instant.ofEpochMilli(at);
        return !marked.isAfter(now) && now.isBefore(marked.plus(VALIDITY));
    }

    /** 재인증이 유효한 마지막 시각. 유효한 재인증이 없으면 null. */
    public static Instant validUntil(HttpSession session, Clock clock) {
        if (!isRecent(session, clock)) {
            return null;
        }
        return Instant.ofEpochMilli((Long) session.getAttribute(ATTRIBUTE)).plus(VALIDITY);
    }

    public static void require(HttpSession session, Clock clock) {
        if (!isRecent(session, clock)) {
            throw new DomainException(ErrorCode.REAUTHENTICATION_REQUIRED, "비밀번호를 다시 확인해 주세요.");
        }
    }
}
