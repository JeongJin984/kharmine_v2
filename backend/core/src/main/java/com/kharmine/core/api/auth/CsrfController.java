package com.kharmine.core.api.auth;

import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 현재 세션의 CSRF 토큰과 헤더 이름 (REST_API 2.1). 로그인·로그아웃 뒤에는 다시 받아야 한다. */
@RestController
@RequestMapping("/api/v1")
class CsrfController {

    record CsrfResponse(String token, String headerName) {
    }

    @GetMapping("/csrf-token")
    ApiResponse<CsrfResponse> csrfToken(CsrfToken token, HttpServletRequest request) {
        return ApiResponses.of(new CsrfResponse(token.getToken(), token.getHeaderName()), request);
    }
}
