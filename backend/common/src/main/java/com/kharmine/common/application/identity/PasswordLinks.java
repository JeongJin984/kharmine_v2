package com.kharmine.common.application.identity;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 비밀번호 설정 링크 (ADR 0036). 토큰은 URL 조각(#) 뒤에 둔다. 조각은 서버로 전송되지 않아
 * 접근 로그·프록시 로그에 토큰이 남지 않는다 (SPEC 5장).
 */
public final class PasswordLinks {

    private PasswordLinks() {
    }

    /** 회원의 비밀번호 설정 화면(React). */
    public static String of(String publicOrigin, String token) {
        return origin(publicOrigin) + "/password-reset#token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    /** 운영자의 비밀번호 설정 화면(관리자 페이지, ADR 0039). */
    public static String ofOperator(String publicOrigin, String token) {
        return origin(publicOrigin) + "/admin/password#token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private static String origin(String publicOrigin) {
        String origin = publicOrigin.endsWith("/")
                ? publicOrigin.substring(0, publicOrigin.length() - 1)
                : publicOrigin;
        return origin;
    }
}
