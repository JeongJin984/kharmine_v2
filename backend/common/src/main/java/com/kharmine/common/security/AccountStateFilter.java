package com.kharmine.common.security;

import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.AccountService.CurrentAccount;
import com.kharmine.common.application.identity.SessionService;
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
 * 매 요청 계정 상태와 권한을 DB에서 다시 읽는다 (AUTH-06, INV-17, admin SPEC A1).
 *
 * <ul>
 *   <li>ACTIVE가 아니거나 절대 만료가 지났으면 세션을 끊고 비로그인으로 처리한다.</li>
 *   <li>권한은 이 요청 동안만 인증 객체에 채운다(세션에는 저장하지 않는다). 그래서 권한을 빼면 다음 요청부터 막힌다.</li>
 * </ul>
 */
public class AccountStateFilter extends OncePerRequestFilter {

    private final AccountService accounts;
    private final SessionService sessions;
    private final Clock clock;

    public AccountStateFilter(AccountService accounts, SessionService sessions, Clock clock) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
            Optional<CurrentAccount> current = clock.instant().isBefore(user.absoluteExpiresAt())
                    ? accounts.currentAccount(user.userId())
                    : Optional.empty();
            HttpSession session = request.getSession(false);
            if (current.isEmpty()) {
                if (session != null) {
                    sessions.close(session.getId());
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
            } else {
                List<SimpleGrantedAuthority> authorities = current.get().permissions().stream()
                        .map(SimpleGrantedAuthority::new)
                        .toList();
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, authorities));
                SecurityContextHolder.setContext(context);
                if (session != null) {
                    sessions.touch(session.getId());
                }
            }
        }
        chain.doFilter(request, response);
    }
}
