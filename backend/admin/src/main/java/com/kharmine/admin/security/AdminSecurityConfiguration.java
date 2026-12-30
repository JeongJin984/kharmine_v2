package com.kharmine.admin.security;

import com.kharmine.admin.web.AdminPaths;
import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.SessionService;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.domain.iam.Permissions;
import com.kharmine.common.security.AccountStateFilter;
import com.kharmine.common.security.SessionLogin;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;

/**
 * Admin 화면의 접근 규칙 (admin WEB 1·2장). 모든 경로는 {@code admin:access} + 화면별 권한이 필요하고,
 * 규칙에 없는 경로는 거부한다. 권한은 매 요청 DB에서 다시 읽으므로 빼면 다음 요청부터 막힌다.
 * ADMIN 와일드카드나 무조건 허용 분기는 없다.
 *
 * <p>화면이 아직 없는 경로(M5)도 규칙은 미리 둔다. 권한이 있으면 404, 없으면 403이다.
 */
@Configuration(proxyBeanMethods = false)
public class AdminSecurityConfiguration {


    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SessionLogin sessionLogin(SessionService sessions, SecurityContextRepository contexts) {
        return new SessionLogin(sessions, contexts);
    }

    @Bean
    SecurityFilterChain adminSecurityFilterChain(
            HttpSecurity http,
            SecurityContextRepository contexts,
            AccountService accounts,
            SessionService sessions,
            AdminMfaPolicy mfa,
            Clock clock)
            throws Exception {
        http.securityContext(context -> context.securityContextRepository(contexts))
                .authorizeHttpRequests(auth -> auth
                        // 403 화면으로의 내부 forward와 오류 dispatch는 다시 검사하지 않는다.
                        .dispatcherTypeMatchers(DispatcherType.FORWARD, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/admin/login", "/admin/assets/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/admin/logout").authenticated()

                        // 2단계 인증 전에 열 수 있는 화면은 이 셋뿐이다. 나머지는 admin(...)이 인증 여부까지 본다.
                        .requestMatchers("/admin/mfa", "/admin/mfa/setup", "/admin/reauthenticate")
                        .access((authentication, context) -> new AuthorizationDecision(
                                isGranted(authentication.get(), Permissions.ADMIN_ACCESS)))

                        .requestMatchers("/admin/groups/**", "/admin/roles/**")
                        .access(admin(mfa, Permissions.IAM_MANAGE))

                        // 계정 만들기와 비밀번호 설정 링크 (ADR 0036). 목록·상세 규칙보다 앞에 둔다.
                        .requestMatchers("/admin/users/new").access(admin(mfa, Permissions.IAM_MANAGE))
                        .requestMatchers(HttpMethod.POST, "/admin/users", "/admin/users/*/password-link")
                        .access(admin(mfa, Permissions.IAM_MANAGE))
                        .requestMatchers(HttpMethod.POST, "/admin/users/*/suspend", "/admin/users/*/unsuspend")
                        .access(admin(mfa, Permissions.USER_SUSPEND))
                        .requestMatchers(HttpMethod.POST, "/admin/users/*/mfa-reset")
                        .access(admin(mfa, Permissions.IAM_MANAGE))
                        .requestMatchers(HttpMethod.POST, "/admin/users/*/community-restriction/**")
                        .access(admin(mfa, Permissions.COMMUNITY_MODERATE))
                        .requestMatchers(HttpMethod.GET, "/admin/users/**").access(admin(mfa, Permissions.USER_READ))

                        .requestMatchers(HttpMethod.POST, "/admin/sessions/*/revoke")
                        .access(admin(mfa, Permissions.SESSION_REVOKE_ANY))
                        .requestMatchers(HttpMethod.GET, "/admin/sessions/**")
                        .access(admin(mfa, Permissions.SESSION_READ_ANY))

                        .requestMatchers("/admin/community-reports/**", "/admin/shared-reports/**", "/admin/posts/**",
                                "/admin/comments/**")
                        .access(admin(mfa, Permissions.COMMUNITY_MODERATE))

                        .requestMatchers(HttpMethod.GET, "/admin/audit-logs/**")
                        .access(admin(mfa, Permissions.AUDIT_READ))

                        .requestMatchers(HttpMethod.GET, "/admin/jobs/new").access(admin(mfa, Permissions.BATCH_RUN))
                        .requestMatchers(HttpMethod.POST, "/admin/jobs/**").access(admin(mfa, Permissions.BATCH_RUN))
                        .requestMatchers(HttpMethod.GET, "/admin/jobs/**").access(admin(mfa, Permissions.BATCH_READ))

                        .requestMatchers(HttpMethod.POST, "/admin/schedules/**", "/admin/market-data/**")
                        .access(admin(mfa, Permissions.BATCH_CONFIGURE))
                        .requestMatchers(HttpMethod.GET, "/admin/schedules/**", "/admin/market-data/**")
                        .access(admin(mfa, Permissions.BATCH_READ))

                        .requestMatchers("/admin", "/admin/")
                        .access(admin(mfa, Permissions.ADMIN_ACCESS))
                        .anyRequest().denyAll())
                .addFilterBefore(
                        new AccountStateFilter(accounts, sessions, clock), AnonymousAuthenticationFilter.class)
                .csrf(Customizer.withDefaults())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(new LoginUrlAuthenticationEntryPoint("/admin/login"))
                        .accessDeniedHandler((request, response, ex) -> {
                            if (!(ex instanceof CsrfException)
                                    && mfa.isPending(request.getSession(false))
                                    && isGranted(SecurityContextHolder.getContext().getAuthentication(),
                                            Permissions.ADMIN_ACCESS)) {
                                response.sendRedirect("/admin/mfa");
                                return;
                            }
                            Telemetry.authorizationDenied();
                            request.setAttribute(
                                    AdminPaths.ERROR_CODE_ATTRIBUTE, ex instanceof CsrfException ? "CSRF_INVALID" : "FORBIDDEN");
                            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                            request.getRequestDispatcher(AdminPaths.FORBIDDEN).forward(request, response);
                        }));
        return http.build();
    }

    /** {@code admin:access}와 화면별 권한을 둘 다 갖고, 필요하면 2단계 인증까지 마쳐야 한다. */
    private static AuthorizationManager<RequestAuthorizationContext> admin(AdminMfaPolicy mfa, String permission) {
        return (authentication, context) -> {
            Authentication current = authentication.get();
            return new AuthorizationDecision(isGranted(current, Permissions.ADMIN_ACCESS)
                    && has(current, permission)
                    && !mfa.isPending(context.getRequest().getSession(false)));
        };
    }

    private static boolean isGranted(Authentication current, String permission) {
        return current != null && current.isAuthenticated() && has(current, permission);
    }

    private static boolean has(Authentication authentication, String permission) {
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> permission.equals(authority.getAuthority()));
    }
}
