package com.kharmine.core.security;

import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.SessionService;
import com.kharmine.common.application.ops.Telemetry;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.security.AccountStateFilter;
import com.kharmine.core.web.ApiErrorWriter;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfException;

/**
 * 사용자 API의 인증 경계. 기본은 전부 거부이고, 로그인 전 엔드포인트만 열어 둔다 (REST_API 2.1).
 * 세션 쿠키로만 인증하며 CSRF는 SPA라고 끄지 않는다 (ARCH 10장).
 */
@Configuration(proxyBeanMethods = false)
// migrate·seed 프로필은 웹 없이 뜬다.
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfiguration {

    private static final String API = "/api/v1";

    private static final String[] PORTFOLIO_PATHS = {
        API + "/portfolios", API + "/portfolios/**", API + "/allocations/**", API + "/reports", API + "/reports/**",
        API + "/report-tags", API + "/report-tags/**"
    };

    @Bean
    SecurityFilterChain apiSecurityFilterChain(
            HttpSecurity http,
            ApiErrorWriter errors,
            SecurityContextRepository contexts,
            AccountService accounts,
            SessionService sessions,
            Clock clock)
            throws Exception {
        http.securityContext(context -> context.securityContextRepository(contexts))
                .authorizeHttpRequests(auth -> auth
                        // 컨테이너 상태 확인용. 상세 정보는 노출하지 않는다(application.yml).
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.GET, API + "/csrf-token").permitAll()
                        .requestMatchers(
                                HttpMethod.POST,
                                API + "/users",
                                API + "/email-verifications",
                                API + "/email-verification-requests",
                                API + "/sessions",
                                API + "/password-reset-requests",
                                API + "/password-resets")
                        .permitAll()
                        // 권한은 매 요청 DB에서 읽은 값으로 판정한다. 소유권은 각 유스케이스의 쿼리가 따로 검사한다.
                        .requestMatchers(HttpMethod.GET, API + "/accounts", API + "/accounts/**", API + "/assets",
                                API + "/asset-slots")
                        .hasAuthority("account:read:own")
                        .requestMatchers(API + "/accounts", API + "/accounts/**").hasAuthority("account:manage:own")
                        // 계좌·거래·포트폴리오를 한 번에 만들므로 세 권한이 모두 필요하다 (ADR 0020).
                        .requestMatchers(API + "/account-imports", API + "/account-imports/**")
                        .hasAllAuthorities("account:manage:own", "transaction:write:own", "portfolio:write:own")
                        .requestMatchers(HttpMethod.GET, API + "/transactions", API + "/transactions/**")
                        .hasAuthority("transaction:read:own")
                        .requestMatchers(API + "/transactions", API + "/transactions/**")
                        .hasAuthority("transaction:write:own")
                        // 포트폴리오·배정·계획·리포트·태그는 같은 권한 묶음이다 (REST_API 2.3).
                        .requestMatchers(HttpMethod.GET, PORTFOLIO_PATHS).hasAuthority("portfolio:read:own")
                        .requestMatchers(PORTFOLIO_PATHS).hasAuthority("portfolio:write:own")
                        // 커뮤니티 (REST_API 2.4). 본인 글인지는 유스케이스가 따로 검사한다.
                        .requestMatchers(HttpMethod.GET, API + "/posts", API + "/posts/**", API + "/post-tags")
                        .hasAuthority("post:read")
                        .requestMatchers(HttpMethod.POST, API + "/posts/*/comments").hasAuthority("comment:create")
                        .requestMatchers(HttpMethod.POST, API + "/posts").hasAuthority("post:create")
                        .requestMatchers(HttpMethod.PATCH, API + "/posts/*").hasAuthority("post:update:own")
                        .requestMatchers(HttpMethod.DELETE, API + "/posts/*").hasAuthority("post:delete:own")
                        .requestMatchers(HttpMethod.PATCH, API + "/comments/*").hasAuthority("comment:update:own")
                        .requestMatchers(HttpMethod.DELETE, API + "/comments/*").hasAuthority("comment:delete:own")
                        .requestMatchers(API + "/community-reports").hasAuthority("community-report:create")
                        .requestMatchers(API + "/me/blocks", API + "/me/blocks/**").hasAuthority("block:manage:own")
                        .requestMatchers(API + "/me/badge-preferences").hasAuthority("badge:manage:own")
                        .anyRequest().authenticated())
                // 필터 빈으로 등록하지 않고 이 체인 안에서만 돈다(보안 컨텍스트가 채워진 뒤여야 한다).
                .addFilterBefore(
                        new AccountStateFilter(accounts, sessions, clock), AnonymousAuthenticationFilter.class)
                .csrf(Customizer.withDefaults())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) ->
                                errors.write(request, response, ErrorCode.AUTHENTICATION_REQUIRED))
                        .accessDeniedHandler((request, response, ex) -> {
                            Telemetry.authorizationDenied();
                            errors.write(
                                    request,
                                    response,
                                    ex instanceof CsrfException ? ErrorCode.CSRF_INVALID : ErrorCode.FORBIDDEN);
                        }));
        return http.build();
    }
}
