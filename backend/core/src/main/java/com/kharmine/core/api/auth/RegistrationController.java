package com.kharmine.core.api.auth;

import com.kharmine.common.application.identity.RegistrationService;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 가입·이메일 확인 (REST_API 2.1). 이메일·토큰은 body로만 받는다. */
@RestController
@RequestMapping("/api/v1")
class RegistrationController {

    record SignUpRequest(String email, String password, String nickname) {
        @Override
        public String toString() {
            return "SignUpRequest[redacted]";
        }
    }

    record TokenRequest(String token) {
        @Override
        public String toString() {
            return "TokenRequest[redacted]";
        }
    }

    record EmailRequest(String email) {
        @Override
        public String toString() {
            return "EmailRequest[redacted]";
        }
    }

    record AccountStatusResponse(AccountStatus accountStatus) {
    }

    private final RegistrationService registration;

    RegistrationController(RegistrationService registration) {
        this.registration = registration;
    }

    /** 이미 가입된 이메일이어도 응답은 같다. 사용자 ID를 돌려주지 않는다. */
    @PostMapping("/users")
    ResponseEntity<ApiResponse<AccountStatusResponse>> signUp(
            @RequestBody SignUpRequest body, HttpServletRequest request) {
        registration.register(body.email(), body.password(), body.nickname());
        return ResponseEntity.created(URI.create("/api/v1/me"))
                .body(ApiResponses.of(new AccountStatusResponse(AccountStatus.PENDING_VERIFICATION), request));
    }

    @PostMapping("/email-verifications")
    ResponseEntity<ApiResponse<AccountStatusResponse>> verify(
            @RequestBody TokenRequest body, HttpServletRequest request) {
        registration.verifyEmail(body.token());
        return ResponseEntity.created(URI.create("/api/v1/me"))
                .body(ApiResponses.of(new AccountStatusResponse(AccountStatus.ACTIVE), request));
    }

    /** 계정이 있든 없든 같은 응답. */
    @PostMapping("/email-verification-requests")
    ResponseEntity<ApiResponse<ApiResponses.Empty>> resend(
            @RequestBody EmailRequest body, HttpServletRequest request) {
        registration.resendVerification(body.email());
        return ResponseEntity.accepted().body(ApiResponses.empty(request));
    }
}
