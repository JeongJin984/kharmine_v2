package com.kharmine.common.application.community;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 커뮤니티 쓰기 횟수 제한 (SPEC 10장): 글·댓글은 사용자당 분당 5회, 신고와 차단은 각각 따로 센다.
 * 프로세스 메모리에 둔다(api 인스턴스가 하나인 P0 기준). 넘으면 429 RATE_LIMITED.
 */
@Component
public class CommunityRateLimiter {

    public enum Action {
        WRITE(5),
        REPORT(10),
        BLOCK(30);

        private final int perMinute;

        Action(int perMinute) {
            this.perMinute = perMinute;
        }
    }

    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final int MAX_TRACKED_KEYS = 100_000;

    private final Clock clock;
    private final Map<String, Deque<Instant>> attempts = new ConcurrentHashMap<>();

    public CommunityRateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** 한 번 쓴 것으로 센다. 한도를 넘었으면 세지 않고 거절한다. */
    public void acquire(UUID userId, Action action) {
        Instant now = clock.instant();
        if (attempts.size() >= MAX_TRACKED_KEYS) {
            attempts.entrySet().removeIf(entry -> {
                synchronized (entry.getValue()) {
                    prune(entry.getValue(), now);
                    return entry.getValue().isEmpty();
                }
            });
        }
        Deque<Instant> recent = attempts.computeIfAbsent(action + ":" + userId, key -> new ArrayDeque<>());
        synchronized (recent) {
            prune(recent, now);
            if (recent.size() >= action.perMinute) {
                long seconds = Math.max(1, Duration.between(now, recent.peekFirst().plus(WINDOW)).toSeconds() + 1);
                throw new DomainException(
                        ErrorCode.RATE_LIMITED,
                        "잠시 후 다시 시도해 주세요.",
                        Map.of("retryAfterSeconds", Long.toString(seconds)));
            }
            recent.addLast(now);
        }
    }

    /** 테스트 격리용. */
    public void reset() {
        attempts.clear();
    }

    private static void prune(Deque<Instant> recent, Instant now) {
        while (!recent.isEmpty() && !recent.peekFirst().plus(WINDOW).isAfter(now)) {
            recent.removeFirst();
        }
    }
}
