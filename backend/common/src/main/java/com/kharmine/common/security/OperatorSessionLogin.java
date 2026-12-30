package com.kharmine.common.security;

import com.kharmine.common.application.identity.SessionStore.SessionActivity;
import com.kharmine.common.application.operator.OperatorService;
import com.kharmine.common.domain.identity.OperatorAccount;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * 운영자 로그인·로그아웃 시 세션 처리 (ADR 0039). 로그인하면 이전 세션을 버리고 새 세션을 만든다(세션 ID 회전).
 * 이전 세션의 CSRF 토큰도 함께 사라진다.
 */
public class OperatorSessionLogin {

    private final OperatorService operators;
    private final SecurityContextRepository contexts;

    public OperatorSessionLogin(OperatorService operators, SecurityContextRepository contexts) {
        this.operators = operators;
        this.contexts = contexts;
    }

    public AuthenticatedOperator establish(
            HttpServletRequest request, HttpServletResponse response, OperatorAccount operator) {
        HttpSession previous = request.getSession(false);
        if (previous != null) {
            operators.closeSession(previous.getId());
            previous.invalidate();
        }
        HttpSession session = request.getSession(true);
        SessionActivity activity = operators.openSession(
                operator.id(), session.getId(), ClientInfo.maskedIp(request), ClientInfo.userAgentSummary(request));
        AuthenticatedOperator principal =
                new AuthenticatedOperator(operator.id(), activity.managementId(), activity.absoluteExpiresAt());
        // 권한은 세션에 넣지 않는다. OperatorStateFilter가 매 요청 DB에서 읽어 채운다.
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return principal;
    }

    public void logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            operators.closeSession(session.getId());
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
    }
}
