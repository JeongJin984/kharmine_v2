package com.kharmine.common.security;

import jakarta.servlet.http.HttpServletRequest;

/** 세션 목록에 보여 줄 접속 정보. IP는 마스킹하고 기기는 요약만 남긴다 (admin SPEC A3). */
public final class ClientInfo {

    private ClientInfo() {
    }

    /** 프록시 헤더는 서버 설정으로 신뢰한 경우에만 컨테이너가 반영한다 (SPEC 5장). */
    public static String ip(HttpServletRequest request) {
        return request.getRemoteAddr();
    }

    public static String maskedIp(HttpServletRequest request) {
        String ip = request.getRemoteAddr();
        if (ip == null || ip.isBlank()) {
            return null;
        }
        if (ip.contains(":")) {
            String[] groups = ip.split(":");
            StringBuilder masked = new StringBuilder();
            for (int i = 0; i < Math.min(3, groups.length); i++) {
                masked.append(groups[i]).append(':');
            }
            return masked.append(":*").toString();
        }
        int lastDot = ip.lastIndexOf('.');
        return lastDot < 0 ? "*" : ip.substring(0, lastDot) + ".*";
    }

    public static String userAgentSummary(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        if (ua == null || ua.isBlank()) {
            return "알 수 없음";
        }
        String browser;
        if (ua.contains("Edg/")) {
            browser = "Edge";
        } else if (ua.contains("Firefox/")) {
            browser = "Firefox";
        } else if (ua.contains("Chrome/")) {
            browser = "Chrome";
        } else if (ua.contains("Safari/")) {
            browser = "Safari";
        } else {
            browser = "기타 브라우저";
        }
        String os;
        if (ua.contains("Windows")) {
            os = "Windows";
        } else if (ua.contains("Android")) {
            os = "Android";
        } else if (ua.contains("iPhone") || ua.contains("iPad")) {
            os = "iOS";
        } else if (ua.contains("Mac OS X")) {
            os = "macOS";
        } else if (ua.contains("Linux")) {
            os = "Linux";
        } else {
            os = "기타 기기";
        }
        return browser + " · " + os;
    }
}
