package com.kharmine.core.security;

import com.kharmine.common.application.identity.SessionService;
import com.kharmine.common.security.SessionLogin;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;

/** 로그인 세션 처리 빈. 웹 없이 뜨는 프로필(migrate·seed)에서도 컨트롤러가 만들어지므로 조건 없이 둔다. */
@Configuration(proxyBeanMethods = false)
public class SessionLoginConfiguration {

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SessionLogin sessionLogin(SessionService sessions, SecurityContextRepository contexts) {
        return new SessionLogin(sessions, contexts);
    }
}
