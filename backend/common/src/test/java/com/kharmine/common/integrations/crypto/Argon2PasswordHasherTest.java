package com.kharmine.common.integrations.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class Argon2PasswordHasherTest {

    @Test
    @DisplayName("해시와 비교")
    void hashesAndMatches() {
        Argon2PasswordHasher hasher = new Argon2PasswordHasher();
        String hash = hasher.hash("correct horse battery");
        assertThat(hash).startsWith("$argon2id$v=19$m=65536,t=3,p=1$");
        assertThat(hasher.matches("correct horse battery", hash)).isTrue();
        assertThat(hasher.matches("wrong horse battery", hash)).isFalse();
    }

    @Test
    @DisplayName("동시에 몰려도 정해진 수만 계산하고, 기다릴 수 있으면 모두 끝난다")
    void neverRunsMoreThanTheLimitAtOnce() throws Exception {
        Argon2PasswordHasher hasher = new Argon2PasswordHasher(2, 40, Duration.ofSeconds(30));
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit(() -> hasher.withSlot(() -> {
                    peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                    Thread.yield();
                    return running.decrementAndGet();
                })));
            }
            for (Future<Integer> result : results) {
                result.get(30, TimeUnit.SECONDS);
            }
        }
        assertThat(peak.get()).isBetween(1, 2);
    }

    @Test
    @DisplayName("자리가 나지 않으면 429로 거절하고, 자리가 나면 다시 받는다")
    void rejectsWhenNoSlotFreesUp() throws Exception {
        Argon2PasswordHasher hasher = new Argon2PasswordHasher(1, 40, Duration.ofMillis(50));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch leave = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Boolean> holder = pool.submit(() -> hasher.withSlot(() -> {
                entered.countDown();
                try {
                    return leave.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> hasher.hash("another password"))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.RATE_LIMITED);
                        assertThat(e.details()).containsEntry("retryAfterSeconds", "5");
                    });
            leave.countDown();
            assertThat(holder.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(hasher.withSlot(() -> "ok")).isEqualTo("ok");
    }
}
