package com.kharmine.common.security;

import com.kharmine.common.application.identity.SessionService;
import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.domain.identity.UserAccount;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * 로그인·로그아웃 시 세션 처리. 로그인하면 이전 세션을 버리고 새 세션을 만든다(세션 ID 회전, ARCH 10장).
 * 이전 세션의 CSRF 토큰도 함께 사라지므로 클라이언트는 토큰을 다시 받아야 한다.
 */
public class SessionLogin {

    private final SessionService sessions;
    private final SecurityContextRepository contexts;

    public SessionLogin(SessionService sessions, SecurityContextRepository contexts) {
        this.sessions = sessions;
        this.contexts = contexts;
    }

    public AuthenticatedUser establish(HttpServletRequest request, HttpServletResponse response, UserAccount user) {
        HttpSession previous = request.getSession(false);
        if (previous != null) {
            sessions.close(previous.getId());
            previous.invalidate();
        }
        HttpSession session = request.getSession(true);
        SessionActivity activity = sessions.open(
                user.id(), session.getId(), ClientInfo.maskedIp(request), ClientInfo.userAgentSummary(request));
        AuthenticatedUser principal =
                new AuthenticatedUser(user.id(), activity.managementId(), activity.absoluteExpiresAt());

        // 권한은 세션에 넣지 않는다. AccountStateFilter가 매 요청 DB에서 읽어 채운다.
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return principal;
    }

    public void logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            sessions.close(session.getId());
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
    }
}
