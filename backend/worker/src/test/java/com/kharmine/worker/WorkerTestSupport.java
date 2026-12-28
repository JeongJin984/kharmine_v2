package com.kharmine.worker;

import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** worker 테스트용 시계와 대기. 실제 시각에 의존하지 않고, 기다리는 대신 시계를 돌린다 (TEST 1장). */
@TestConfiguration(proxyBeanMethods = false)
public class WorkerTestSupport {

    public static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        public void advance(Duration duration) {
            now.updateAndGet(current -> current.plus(duration));
        }

        public void set(Instant instant) {
            now.set(instant);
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
            return Clock.fixed(now.get(), zone);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    /** 기다린 시간을 기록하고 그만큼 시계를 돌린다. */
    public static final class RecordingSleeper implements Sleeper {

        public final List<Duration> slept = new CopyOnWriteArrayList<>();
        private final MutableClock clock;

        RecordingSleeper(MutableClock clock) {
            this.clock = clock;
        }

        @Override
        public void sleep(Duration duration) {
            slept.add(duration);
            clock.advance(duration);
        }
    }

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock();
    }

    @Bean
    @Primary
    RecordingSleeper testSleeper(MutableClock clock) {
        return new RecordingSleeper(clock);
    }
}
