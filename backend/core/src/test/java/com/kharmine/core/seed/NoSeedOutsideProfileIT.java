package com.kharmine.core.seed;

import static org.assertj.core.api.Assertions.assertThat;

import com.kharmine.common.testsupport.KharmineMySql;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 평소의 api 프로세스(seed 프로필 아님)에는 seed 실행기가 없다. */
@SpringBootTest(properties = "APP_ENV=local")
class NoSeedOutsideProfileIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @Autowired
    ApplicationContext context;

    @Test
    void apiProcessHasNoSeedRunner() {
        assertThat(context.getBeansOfType(SeedRunner.class)).isEmpty();
    }
}
