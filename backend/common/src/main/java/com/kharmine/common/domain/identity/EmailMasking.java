package com.kharmine.common.domain.identity;

/** 운영 화면용 이메일 가리기 (admin SPEC A3). 앞 두 글자와 도메인만 남긴다. 예: {@code gaRam@naver.com → ga***@naver.com}. */
public final class EmailMasking {

    private EmailMasking() {
    }

    public static String mask(String email) {
        if (email == null) {
            return "(탈퇴)";
        }
        int at = email.lastIndexOf('@');
        if (at <= 0) {
            return "***";
        }
        String local = email.substring(0, at);
        String visible = local.codePointCount(0, local.length()) <= 2
                ? local.substring(0, local.offsetByCodePoints(0, 1))
                : local.substring(0, local.offsetByCodePoints(0, 2));
        return visible + "***" + email.substring(at);
    }
}
