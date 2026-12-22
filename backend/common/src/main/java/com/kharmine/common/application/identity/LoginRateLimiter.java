package com.kharmine.common.application.identity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 로그인 실패 제한: 계정 해시·IP 각각 15분당 10회 (SPEC 5장). 무기한 잠금은 하지 않는다.
 * 프로세스 메모리에 둔다(첫 버전은 프로세스 1개, ARCH D-01).
 */
@Component
public class LoginRateLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int MAX_TRACKED_KEYS = 100_000;

    private final Clock clock;
    private final int maxFailures;
    private final Map<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    public LoginRateLimiter(Clock clock, @Value("${kharmine.auth.login-max-failures:10}") int maxFailures) {
        this.clock = clock;
        this.maxFailures = maxFailures;
    }

    /** 막혀 있으면 다시 시도할 수 있을 때까지 남은 초. */
    public OptionalLong retryAfterSeconds(String key) {
        Deque<Instant> attempts = failures.get(key);
        if (attempts == null) {
            return OptionalLong.empty();
        }
        Instant now = clock.instant();
        synchronized (attempts) {
            prune(attempts, now);
            if (attempts.size() < maxFailures) {
                return OptionalLong.empty();
            }
            long seconds = Duration.between(now, attempts.peekFirst().plus(WINDOW)).toSeconds() + 1;
            return OptionalLong.of(Math.max(seconds, 1));
        }
    }

    public void recordFailure(String key) {
        Instant now = clock.instant();
        if (failures.size() >= MAX_TRACKED_KEYS) {
            failures.entrySet().removeIf(entry -> {
                synchronized (entry.getValue()) {
                    prune(entry.getValue(), now);
                    return entry.getValue().isEmpty();
                }
            });
        }
        Deque<Instant> attempts = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (attempts) {
            prune(attempts, now);
            attempts.addLast(now);
        }
    }

    /** 테스트 격리용. */
    public void reset() {
        failures.clear();
    }

    private static void prune(Deque<Instant> attempts, Instant now) {
        Instant threshold = now.minus(WINDOW);
        while (!attempts.isEmpty() && !attempts.peekFirst().isAfter(threshold)) {
            attempts.removeFirst();
        }
    }
}
