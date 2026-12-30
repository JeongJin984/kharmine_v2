package com.kharmine.core.api.auth;

import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.PasswordResetService;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 일회용 링크로 비밀번호 정하기와 비밀번호 변경 (REST_API 2.1). 링크는 운영자가 어드민에서 낸다(ADR 0036). */
@RestController
@RequestMapping("/api/v1")
class PasswordController {

    record ResetConfirmation(String token, String newPassword) {
        @Override
        public String toString() {
            return "ResetConfirmation[redacted]";
        }
    }

    record PasswordChange(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "PasswordChange[redacted]";
        }
    }

    private final PasswordResetService resets;
    private final AccountService accounts;

    PasswordController(PasswordResetService resets, AccountService accounts) {
        this.resets = resets;
        this.accounts = accounts;
    }

    /** 새 계정의 첫 비밀번호와 잊어버린 비밀번호가 같은 경로다. 성공하면 그 사용자의 세션이 모두 끊긴다. */
    @PostMapping("/password-resets")
    ResponseEntity<ApiResponse<ApiResponses.Empty>> reset(
            @RequestBody ResetConfirmation body, HttpServletRequest request) {
        resets.reset(body.token(), body.newPassword());
        return ResponseEntity.created(URI.create("/api/v1/sessions")).body(ApiResponses.empty(request));
    }

    @PutMapping("/me/password")
    ResponseEntity<Void> change(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody PasswordChange body) {
        accounts.changePassword(user.userId(), body.currentPassword(), body.newPassword());
        return ResponseEntity.noContent().build();
    }
}
