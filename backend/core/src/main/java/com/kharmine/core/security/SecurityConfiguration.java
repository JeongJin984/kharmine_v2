package com.kharmine.core.security;

import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.core.web.ApiErrorWriter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfException;

/**
 * 인증 경계 (M0). 기본은 전부 거부이고 로그인 수단은 아직 없다. 가입·로그인·CSRF 토큰 발급은 M1에서 추가한다.
 * CSRF는 SPA라고 끄지 않는다 (ARCH 10장).
 */
@Configuration(proxyBeanMethods = false)
// migrate 프로필은 웹 없이 뜬다.
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfiguration {

    @Bean
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, ApiErrorWriter errors) throws Exception {
        http.authorizeHttpRequests(auth -> auth
                        // 컨테이너 상태 확인용. 상세 정보는 노출하지 않는다(application.yml).
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .anyRequest().authenticated())
                .csrf(Customizer.withDefaults())
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, ex) ->
                                errors.write(request, response, ErrorCode.AUTHENTICATION_REQUIRED))
                        .accessDeniedHandler((request, response, ex) -> errors.write(
                                request,
                                response,
                                ex instanceof CsrfException ? ErrorCode.CSRF_INVALID : ErrorCode.FORBIDDEN)));
        return http.build();
    }
}
