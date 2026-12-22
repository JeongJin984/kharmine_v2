package com.kharmine.common.application.time;

import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 시각은 항상 주입한 {@link Clock}으로 얻는다 (ARCH 4장). 테스트는 고정 Clock 빈으로 바꾼다.
 * {@code Instant.now()}·{@code LocalDateTime.now()}를 직접 부르지 않는다.
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }
}
