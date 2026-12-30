package com.kharmine.common.security;

import com.kharmine.common.application.operator.OperatorService;
import com.kharmine.common.application.operator.OperatorService.CurrentOperator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 관리자 페이지에서 매 요청 운영자 상태와 권한을 DB에서 다시 읽는다 (admin SPEC A1, ADR 0039).
 *
 * <ul>
 *   <li>세션의 주체가 운영자({@link AuthenticatedOperator})가 아니면 비로그인으로 처리한다. 회원 세션은 통하지 않는다.</li>
 *   <li>ACTIVE가 아니거나 절대 만료가 지났으면 세션을 끊는다.</li>
 *   <li>권한은 이 요청 동안만 인증 객체에 채운다. 그래서 권한을 빼면 다음 요청부터 막힌다.</li>
 * </ul>
 */
public class OperatorStateFilter extends OncePerRequestFilter {

    private final OperatorService operators;
    private final Clock clock;

    public OperatorStateFilter(OperatorService operators, Clock clock) {
        this.operators = operators;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedOperator operator) {
            Optional<CurrentOperator> current = clock.instant().isBefore(operator.absoluteExpiresAt())
                    ? operators.current(operator.operatorId())
                    : Optional.empty();
            HttpSession session = request.getSession(false);
            if (current.isEmpty()) {
                if (session != null) {
                    operators.closeSession(session.getId());
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
            } else {
                List<SimpleGrantedAuthority> authorities = current.get().permissions().stream()
                        .map(SimpleGrantedAuthority::new)
                        .toList();
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(
                        UsernamePasswordAuthenticationToken.authenticated(operator, null, authorities));
                SecurityContextHolder.setContext(context);
                if (session != null) {
                    operators.touchSession(session.getId());
                }
            }
        } else if (authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)) {
            // 운영자가 아닌 주체(예: 회원 세션)는 관리자 페이지에서 인정하지 않는다.
            SecurityContextHolder.clearContext();
        }
        chain.doFilter(request, response);
    }
}
