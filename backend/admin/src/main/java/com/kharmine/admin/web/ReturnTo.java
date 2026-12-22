package com.kharmine.admin.web;

import com.kharmine.admin.web.support.ReturnPaths;

/** 재인증 뒤 돌아갈 주소. {@code /admin/} 아래 상대 경로만 허용한다 (admin WEB 2.1). 그 밖에는 운영 현황으로 보낸다. */
final class ReturnTo {

    static final String DEFAULT = "/admin";

    private ReturnTo() {
    }

    static String safe(String returnTo) {
        return ReturnPaths.safe(returnTo, DEFAULT);
    }
}
