package com.kharmine.core.support;

import com.kharmine.common.application.identity.AccountMailer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 테스트용 시계와 메일함. 실제 시각·실제 SMTP에 의존하지 않는다 (TEST 1장). */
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

    /** 보낸 메일의 토큰을 주소별로 기억한다. */
    public static final class TestMailbox implements AccountMailer {

        private final Map<String, String> verificationTokens = new ConcurrentHashMap<>();
        private final Map<String, String> resetTokens = new ConcurrentHashMap<>();
        private final AtomicInteger sent = new AtomicInteger();

        @Override
        public void sendEmailVerification(String email, String token) {
            verificationTokens.put(email, token);
            sent.incrementAndGet();
        }

        @Override
        public void sendPasswordReset(String email, String token) {
            resetTokens.put(email, token);
            sent.incrementAndGet();
        }

        public String verificationToken(String email) {
            return verificationTokens.get(email);
        }

        public String resetToken(String email) {
            return resetTokens.get(email);
        }

        public int sentCount() {
            return sent.get();
        }
    }

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock();
    }

    @Bean
    @Primary
    TestMailbox testMailbox() {
        return new TestMailbox();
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
