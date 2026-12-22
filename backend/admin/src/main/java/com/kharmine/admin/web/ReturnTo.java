package com.kharmine.admin.web;

import java.util.regex.Pattern;

/** 재인증 뒤 돌아갈 주소. {@code /admin/} 아래 상대 경로만 허용한다 (admin WEB 2.1). 그 밖에는 운영 현황으로 보낸다. */
final class ReturnTo {

    static final String DEFAULT = "/admin";
    // 스킴·호스트·역슬래시·제어문자·상위 경로 이동을 막는다.
    private static final Pattern ALLOWED = Pattern.compile("^/admin(/[A-Za-z0-9._~\\-/]*)?(\\?[A-Za-z0-9._~\\-=&%]*)?$");

    private ReturnTo() {
    }

    static String safe(String returnTo) {
        if (returnTo == null
                || returnTo.length() > 512
                || !ALLOWED.matcher(returnTo).matches()
                || returnTo.contains("//")
                || returnTo.contains("..")) {
            return DEFAULT;
        }
        return returnTo;
    }
}
