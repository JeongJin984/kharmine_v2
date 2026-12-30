package com.kharmine.core.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 테스트용 시계와 대역. 실제 시각에 의존하지 않는다 (TEST 1장). */
@TestConfiguration(proxyBeanMethods = false)
public class TestSupportConfiguration {

    /** 앞으로만 움직일 수 있는 시계. 세션 저장소(Spring Session)는 실제 시각을 쓰므로 현재 시각에서 시작한다. */
    public static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        public void advance(Duration duration) {
            now.updateAndGet(current -> current.plus(duration));
        }

        public void resetToNow() {
            now.set(Instant.now());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock();
    }

    @Bean
    FakeBrokerAccountReader fakeBrokerAccountReader() {
        return new FakeBrokerAccountReader();
    }

    @Bean
    @Primary
    FakeReportBodyStore fakeReportBodyStore() {
        return new FakeReportBodyStore();
    }
}
