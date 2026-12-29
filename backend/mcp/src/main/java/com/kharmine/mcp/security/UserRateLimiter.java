package com.kharmine.mcp.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** 사용자별 분당 요청 수. mcp는 한 대만 띄우므로 메모리에 둔다. */
@Component
class UserRateLimiter {

    static final int LIMIT = 60;
    static final Duration WINDOW = Duration.ofMinutes(1);

    private record Window(Instant startedAt, int count) {
    }

    private final Map<UUID, Window> windows = new ConcurrentHashMap<>();
    private final Clock clock;

    UserRateLimiter(Clock clock) {
        this.clock = clock;
    }

    boolean tryAcquire(UUID userId) {
        Instant now = clock.instant();
        Window window = windows.compute(userId, (id, current) ->
                current == null || !current.startedAt().plus(WINDOW).isAfter(now)
                        ? new Window(now, 1)
                        : new Window(current.startedAt(), Math.min(current.count() + 1, LIMIT + 1)));
        return window.count() <= LIMIT;
    }
}
