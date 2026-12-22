package com.kharmine.common.application.marketdata;

import com.kharmine.common.application.marketdata.PriceFetcher.Sleeper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 제공자 호출 한도의 토큰 버킷 하나. 운영자 키 하나의 한도를 전 사용자가 나눠 쓰므로 worker 메모리에 하나만 둔다
 * (worker는 1개, ARCH D-01). 화면 갱신과 매일 전체 갱신이 같은 버킷을 쓴다.
 * 한도를 넘는 호출은 버리지 않고 기다렸다가 처리한다.
 */
public class ProviderRateLimiter {

    private final Clock clock;
    private final int permitsPerSecond;
    private double available;
    private Instant lastRefill;
    private long totalWaitedMillis;

    public ProviderRateLimiter(Clock clock, int permitsPerSecond) {
        if (permitsPerSecond < 1) {
            throw new IllegalArgumentException("permitsPerSecond must be positive");
        }
        this.clock = clock;
        this.permitsPerSecond = permitsPerSecond;
        this.available = permitsPerSecond;
        this.lastRefill = clock.instant();
    }

    /** {@code permits}개를 쓸 수 있을 때까지 기다린다. 버킷 크기보다 큰 요청은 버킷 크기씩 나눠 기다린다. */
    public synchronized void acquire(int permits, Sleeper sleeper) {
        int remaining = permits;
        while (remaining > 0) {
            int chunk = Math.min(remaining, permitsPerSecond);
            refill();
            if (available < chunk) {
                long waitMillis = (long) Math.ceil((chunk - available) * 1000.0 / permitsPerSecond);
                totalWaitedMillis += waitMillis;
                sleeper.sleep(Duration.ofMillis(waitMillis));
                refill();
                // 테스트용 Sleeper가 시계를 움직이지 않아도 멈추지 않게, 기다린 만큼은 채워진 것으로 본다.
                available = Math.max(available, chunk);
            }
            available -= chunk;
            remaining -= chunk;
        }
    }

    public synchronized long totalWaitedMillis() {
        return totalWaitedMillis;
    }

    private void refill() {
        Instant now = clock.instant();
        long elapsedMillis = Math.max(0, Duration.between(lastRefill, now).toMillis());
        available = Math.min(permitsPerSecond, available + elapsedMillis * permitsPerSecond / 1000.0);
        lastRefill = now;
    }
}
