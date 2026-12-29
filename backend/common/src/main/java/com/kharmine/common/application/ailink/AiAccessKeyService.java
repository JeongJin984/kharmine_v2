package com.kharmine.common.application.ailink;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 연결 키 (SPEC 11.1, ADR 0031). 사용자가 자기 AI 앱에 넣는 키다. 원문은 만들 때 한 번만 돌려주고 해시만 저장한다.
 * 이 키로는 MCP 도구만 쓸 수 있고 REST API와 어드민에는 들어갈 수 없다.
 */
@Service
public class AiAccessKeyService {

    public static final int MAX_KEYS = 5;
    public static final Duration LIFETIME = Duration.ofDays(90);
    public static final String PREFIX = "khm_";
    private static final Duration LAST_USED_RESOLUTION = Duration.ofMinutes(1);

    public record KeyRow(
            UUID id, UUID userId, String name, String hint, Instant createdAt, Instant expiresAt, Instant lastUsedAt) {
    }

    /** {@code key}는 원문이다. 이 응답 말고는 어디에도 남지 않는다. */
    public record Created(KeyRow row, String key) {

        @Override
        public String toString() {
            return "Created[" + row.id() + ", redacted]";
        }
    }

    public interface Store {

        void insert(KeyRow row, String keyHash);

        /** 만든 순서의 역순. 만료된 키도 나온다. */
        List<KeyRow> findByUser(UUID userId);

        Optional<KeyRow> findByHash(String keyHash);

        void touch(UUID id, Instant at);

        boolean delete(UUID id, UUID userId);

        void deleteAllOfUser(UUID userId);
    }

    private final Store store;
    private final LedgerStore users;
    private final Ids ids;
    private final Clock clock;

    public AiAccessKeyService(Store store, LedgerStore users, Ids ids, Clock clock) {
        this.store = store;
        this.users = users;
        this.ids = ids;
        this.clock = clock;
    }

    /** 재인증은 호출자(컨트롤러)가 먼저 확인한다. */
    @Transactional
    public Created create(UUID userId, String rawName) {
        String name = rawName == null ? "" : rawName.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 40) {
            throw new DomainException(
                    ErrorCode.INVALID_REQUEST, "키 이름은 1~40자로 입력해 주세요.", Map.of("field", "name"));
        }
        // 한도 확인과 생성 사이에 다른 요청이 끼어들지 못하게 사용자 행을 잠근다.
        users.lockOwner(userId);
        if (store.findByUser(userId).size() >= MAX_KEYS) {
            throw new DomainException(
                    ErrorCode.AI_KEY_LIMIT_EXCEEDED, "AI 연결 키는 " + MAX_KEYS + "개까지 만들 수 있습니다. 쓰지 않는 키를 지워 주세요.",
                    Map.of("limit", Integer.toString(MAX_KEYS)));
        }
        String key = PREFIX + OneTimeTokens.newToken();
        Instant now = clock.instant();
        KeyRow row = new KeyRow(
                ids.next(), userId, name, key.substring(key.length() - 4), now, now.plus(LIFETIME), null);
        store.insert(row, OneTimeTokens.hash(key));
        return new Created(row, key);
    }

    @Transactional(readOnly = true)
    public List<KeyRow> list(UUID userId) {
        return store.findByUser(userId);
    }

    /** 남의 키 ID는 404 (존재 여부를 숨긴다). 지우면 다음 요청부터 막힌다. */
    @Transactional
    public void delete(UUID userId, UUID keyId) {
        if (!store.delete(keyId, userId)) {
            throw new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다.");
        }
    }

    /** 유효한 키의 주인. 계정 상태와 권한은 호출자가 매 요청 다시 읽는다. */
    @Transactional
    public Optional<KeyRow> authenticate(String key) {
        if (key == null || !key.startsWith(PREFIX) || key.length() > 100) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Optional<KeyRow> found = store.findByHash(OneTimeTokens.hash(key)).filter(row -> row.expiresAt().isAfter(now));
        found.filter(row -> row.lastUsedAt() == null || row.lastUsedAt().plus(LAST_USED_RESOLUTION).isBefore(now))
                .ifPresent(row -> store.touch(row.id(), now));
        return found;
    }
}
