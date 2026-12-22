package com.kharmine.core.seed;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Compose의 seed 작업: migrate 다음, api·admin·worker 전에 core 이미지를 seed 프로필로 실행한다.
 * 운영 프로필에서는 이 설정이 로드되지 않고, 로드되더라도 APP_ENV 검사에서 막힌다.
 */
@Configuration(proxyBeanMethods = false)
@Profile(SeedConfiguration.PROFILE)
public class SeedConfiguration {

    public static final String PROFILE = "seed";

    @Bean
    SeedRunner seedRunner(@Value("${APP_ENV:}") String appEnv, ObjectProvider<DevSeeder> seeders) {
        return new SeedRunner(appEnv, seeders.orderedStream().toList());
    }
}
