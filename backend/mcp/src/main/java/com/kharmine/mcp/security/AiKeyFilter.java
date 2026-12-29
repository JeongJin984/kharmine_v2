package com.kharmine.mcp.security;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.ailink.AiAccessKeyService.KeyRow;
import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.AccountService.CurrentAccount;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** {@code Authorization: Bearer <AI 연결 키>}를 확인한다. 계정 상태와 권한은 매 요청 DB에서 다시 읽는다. */
final class AiKeyFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final AiAccessKeyService keys;
    private final AccountService accounts;
    private final UserRateLimiter limiter;

    AiKeyFilter(AiAccessKeyService keys, AccountService accounts, UserRateLimiter limiter) {
        this.keys = keys;
        this.accounts = accounts;
        this.limiter = limiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<CurrentAccount> account = bearer(request)
                .flatMap(keys::authenticate)
                .map(KeyRow::userId)
                .flatMap(accounts::currentAccount);
        if (account.isPresent()) {
            CurrentAccount current = account.get();
            if (!limiter.tryAcquire(current.userId())) {
                response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(UserRateLimiter.WINDOW.toSeconds()));
                response.setStatus(429);
                return;
            }
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new AiUser(current.userId()), null,
                    current.permissions().stream().map(SimpleGrantedAuthority::new).toList()));
            SecurityContextHolder.setContext(context);
        }
        chain.doFilter(request, response);
    }

    private static Optional<String> bearer(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())
                ? Optional.of(header.substring(BEARER.length()).strip())
                : Optional.empty();
    }
}
