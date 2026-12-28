package com.kharmine.admin.security;

import jakarta.servlet.http.HttpSession;

/**
 * 이 세션이 2단계 인증을 마쳤는지. 표시는 세션에만 두고, 로그인하면 세션이 새로 만들어지므로 함께 사라진다.
 * 사용자 앱에서 로그인한 세션에는 표시가 없어 Admin에 들어올 때 코드를 묻는다.
 */
public record AdminMfaPolicy(boolean required) {

    private static final String VERIFIED = "kharmine.mfaVerified";

    public boolean isPending(HttpSession session) {
        return required && (session == null || !Boolean.TRUE.equals(session.getAttribute(VERIFIED)));
    }

    public static void markVerified(HttpSession session) {
        session.setAttribute(VERIFIED, Boolean.TRUE);
    }
}
