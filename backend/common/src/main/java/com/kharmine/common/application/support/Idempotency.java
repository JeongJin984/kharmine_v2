package com.kharmine.common.application.support;

import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 생성 요청의 중복 방지 (REST_API 1.9). 범위는 (사용자, 메서드, 경로 템플릿, 키)이고 수명은 24시간이다.
 *
 * <ul>
 *   <li>같은 키·같은 내용 → 처음 만든 자원의 ID를 돌려준다(다시 만들지 않는다).</li>
 *   <li>같은 키·다른 내용 → {@code 409 IDEMPOTENCY_KEY_REUSED}.</li>
 *   <li>동시 요청 → 고유 제약으로 하나만 실행되고, 나머지는 그 결과를 기다렸다가 받는다.</li>
 * </ul>
 * 호출자는 돌려받은 ID로 자원을 다시 읽으면서 소유권을 다시 검사한다.
 */
@Component
public class Idempotency {

    public interface Store {

        record Existing(String requestHash, String resultRef, Instant expiresAt) {
        }

        /** 새로 넣었으면 true. 이미 있으면(다른 트랜잭션이 넣는 중이면 끝날 때까지 기다린 뒤) false. */
        boolean tryInsert(
                String actorScope, String method, String route, String key, String requestHash, Instant expiresAt);

        /** 수명이 끝난 같은 키를 새 요청으로 바꾼다. 바꿨으면 true. */
        boolean replaceExpired(
                String actorScope, String method, String route, String key, String requestHash, Instant now,
                Instant expiresAt);

        Optional<Existing> find(String actorScope, String method, String route, String key);

        void saveResult(String actorScope, String method, String route, String key, String resultRef);

        int deleteExpired(Instant now);
    }

    public record Outcome(UUID resourceId, boolean replayed) {
    }

    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._~-]{8,128}");

    private final Store store;
    private final Clock clock;

    public Idempotency(Store store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /**
     * {@code create}는 같은 트랜잭션 안에서 실행된다. 실패하면 멱등키 기록도 함께 롤백되어 같은 키로 다시 시도할 수 있다.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public Outcome once(
            UUID actorUserId, String method, String route, String key, String requestHash, Supplier<UUID> create) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST,
                    "Idempotency-Key 헤더가 필요합니다(영문·숫자·._~- 8~128자).",
                    Map.of("field", "Idempotency-Key"));
        }
        String scope = "user:" + actorUserId;
        Instant now = clock.instant();
        if (store.tryInsert(scope, method, route, key, requestHash, now.plus(LIFETIME))) {
            UUID created = create.get();
            store.saveResult(scope, method, route, key, created.toString());
            return new Outcome(created, false);
        }
        Store.Existing existing = store.find(scope, method, route, key)
                .orElseThrow(() -> new IllegalStateException("Idempotency record vanished"));
        if (!existing.expiresAt().isAfter(now)
                && store.replaceExpired(scope, method, route, key, requestHash, now, now.plus(LIFETIME))) {
            // 24시간이 지난 키는 새 요청으로 본다.
            UUID created = create.get();
            store.saveResult(scope, method, route, key, created.toString());
            return new Outcome(created, false);
        }
        if (!existing.requestHash().equals(requestHash)) {
            throw new DomainException(
                    ErrorCode.IDEMPOTENCY_KEY_REUSED, "같은 요청 키로 다른 내용을 보낼 수 없습니다. 새 키로 다시 시도해 주세요.");
        }
        if (existing.resultRef() == null) {
            // 먼저 온 요청이 아직 끝나지 않은 상태로 보인다(같은 트랜잭션 격리에서 드물게 발생).
            throw new DomainException(
                    ErrorCode.IDEMPOTENCY_KEY_REUSED, "같은 요청이 처리되는 중입니다. 잠시 후 다시 시도해 주세요.");
        }
        return new Outcome(UUID.fromString(existing.resultRef()), true);
    }
}
