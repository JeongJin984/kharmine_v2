package com.kharmine.common.integrations.crypto;

import com.kharmine.common.application.identity.PasswordHasher;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Argon2id, 메모리 64 MiB · 반복 3 · 병렬 1 (ARCH 10장).
 *
 * <p>계산 한 번이 힙 64 MiB를 쓰므로 동시에 도는 수를 묶는다. 묶지 않으면 로그인하지 않은 사람도 동시 요청만으로
 * 프로세스의 메모리를 다 쓰게 할 수 있다. 자리가 나지 않으면 429로 거절한다. DB 연결을 잡은 채 부르지 않는다.
 */
@Component
class Argon2PasswordHasher implements PasswordHasher {

    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final int PARALLELISM = 1;
    private static final int MEMORY_KIB = 64 * 1024;
    private static final int ITERATIONS = 3;

    private static final int MAX_CONCURRENT = 2;
    private static final int MAX_WAITING = 40;
    private static final Duration MAX_WAIT = Duration.ofSeconds(5);

    private final Argon2PasswordEncoder encoder =
            new Argon2PasswordEncoder(SALT_BYTES, HASH_BYTES, PARALLELISM, MEMORY_KIB, ITERATIONS);
    private final Semaphore slots;
    private final int maxWaiting;
    private final Duration maxWait;

    @Autowired
    Argon2PasswordHasher() {
        this(MAX_CONCURRENT, MAX_WAITING, MAX_WAIT);
    }

    Argon2PasswordHasher(int maxConcurrent, int maxWaiting, Duration maxWait) {
        this.slots = new Semaphore(maxConcurrent, true);
        this.maxWaiting = maxWaiting;
        this.maxWait = maxWait;
    }

    @Override
    public String hash(String rawPassword) {
        return withSlot(() -> encoder.encode(rawPassword));
    }

    @Override
    public boolean matches(String rawPassword, String hash) {
        return withSlot(() -> encoder.matches(rawPassword, hash));
    }

    <T> T withSlot(Supplier<T> work) {
        if (slots.getQueueLength() >= maxWaiting) {
            throw busy();
        }
        try {
            if (!slots.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw busy();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw busy();
        }
        try {
            return work.get();
        } finally {
            slots.release();
        }
    }

    private static DomainException busy() {
        return new DomainException(
                ErrorCode.RATE_LIMITED,
                "지금 요청이 많습니다. 잠시 후 다시 시도해 주세요.",
                Map.of("retryAfterSeconds", "5"));
    }
}
