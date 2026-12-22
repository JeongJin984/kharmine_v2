package com.kharmine.admin.web.support;

import java.util.regex.Pattern;

/** 돌아갈 화면 주소. {@code /admin} 아래 상대 경로만 허용한다(열린 리다이렉트 방지, admin WEB 2.1). */
public final class ReturnPaths {

    // 스킴·호스트·역슬래시·제어문자·상위 경로 이동을 막는다.
    private static final Pattern ALLOWED = Pattern.compile("^/admin(/[A-Za-z0-9._~\\-/]*)?(\\?[A-Za-z0-9._~\\-=&%]*)?$");

    private ReturnPaths() {
    }

    public static String safe(String value, String fallback) {
        if (value == null
                || value.length() > 512
                || !ALLOWED.matcher(value).matches()
                || value.contains("//")
                || value.contains("..")) {
            return fallback;
        }
        return value;
    }
}
