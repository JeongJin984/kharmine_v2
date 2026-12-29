package com.kharmine.mcp.security;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.identity.AccountService;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * mcp 앱의 인증 경계 (ARCH 10장). AI 연결 키만 받고 세션 쿠키는 읽지 않는다. 브라우저가 자동으로 붙이는 자격 증명이
 * 없으므로 CSRF 토큰은 쓰지 않는다(다른 출처의 브라우저 요청은 컨트롤러가 Origin으로 막는다).
 */
@Configuration(proxyBeanMethods = false)
class McpSecurityConfiguration {

    @Bean
    SecurityFilterChain mcpSecurityFilterChain(
            HttpSecurity http, AiAccessKeyService keys, AccountService accounts, UserRateLimiter limiter)
            throws Exception {
        http.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // 405 같은 상태 코드가 오류 화면을 거치며 403으로 바뀌지 않게 한다. 메시지는 내보내지 않는다.
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/mcp").authenticated()
                        .anyRequest().denyAll())
                .addFilterBefore(new AiKeyFilter(keys, accounts, limiter), AnonymousAuthenticationFilter.class)
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) -> {
                            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                            response.setStatus(401);
                        })
                        .accessDeniedHandler((request, response, ex) -> response.setStatus(403)));
        return http.build();
    }
}
