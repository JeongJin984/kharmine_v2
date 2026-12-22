package com.kharmine.core.api.auth;

import com.kharmine.common.application.identity.AuthenticationService;
import com.kharmine.common.domain.identity.UserAccount;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.common.security.ClientInfo;
import com.kharmine.common.security.Reauthentication;
import com.kharmine.common.security.SessionLogin;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 로그인·로그아웃·재인증 (REST_API 2.1). 로그인·로그아웃 뒤에는 클라이언트가 CSRF 토큰을 다시 받는다. */
@RestController
@RequestMapping("/api/v1")
class SessionController {

    record LoginRequest(String email, String password) {
        @Override
        public String toString() {
            return "LoginRequest[redacted]";
        }
    }

    record PasswordRequest(String password) {
        @Override
        public String toString() {
            return "PasswordRequest[redacted]";
        }
    }

    record LoginResponse(UUID userId, String nickname, UUID sessionManagementId) {
    }

    record ReauthenticationResponse(Instant validUntil) {
    }

    private final AuthenticationService authentication;
    private final SessionLogin sessionLogin;
    private final Clock clock;

    SessionController(AuthenticationService authentication, SessionLogin sessionLogin, Clock clock) {
        this.authentication = authentication;
        this.sessionLogin = sessionLogin;
        this.clock = clock;
    }

    @PostMapping("/sessions")
    ResponseEntity<ApiResponse<LoginResponse>> login(
            @RequestBody LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        UserAccount user = authentication.login(body.email(), body.password(), ClientInfo.ip(request));
        AuthenticatedUser principal = sessionLogin.establish(request, response, user);
        return ResponseEntity.created(URI.create("/api/v1/sessions/current"))
                .body(ApiResponses.of(
                        new LoginResponse(user.id(), user.nickname(), principal.sessionManagementId()), request));
    }

    @DeleteMapping("/sessions/current")
    ResponseEntity<Void> logout(HttpServletRequest request) {
        sessionLogin.logout(request);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/reauthentications")
    ResponseEntity<ApiResponse<ReauthenticationResponse>> reauthenticate(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody PasswordRequest body,
            HttpServletRequest request) {
        authentication.verifyPassword(user.userId(), body.password());
        Instant validUntil = Reauthentication.mark(request.getSession(), clock);
        return ResponseEntity.created(URI.create("/api/v1/me"))
                .body(ApiResponses.of(new ReauthenticationResponse(validUntil), request));
    }
}
