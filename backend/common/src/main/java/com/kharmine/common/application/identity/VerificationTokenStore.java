package com.kharmine.common.application.identity;

import com.kharmine.common.domain.identity.TokenPurpose;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 일회용 토큰 저장소. 원문이 아니라 해시만 다룬다. */
public interface VerificationTokenStore {

    record TokenRow(UUID id, UUID userId, TokenPurpose purpose, Instant expiresAt, Instant consumedAt) {
    }

    void insert(UUID id, UUID userId, TokenPurpose purpose, String tokenHash, Instant expiresAt, Instant createdAt);

    /** 행을 잠그고 읽는다. 같은 토큰을 동시에 두 번 쓰지 못하게 한다. */
    Optional<TokenRow> findByHashForUpdate(String tokenHash);

    void markConsumed(UUID id, Instant at);

    /** 같은 용도의 아직 안 쓴 토큰을 모두 못 쓰게 만든다(새 토큰 발급·재설정 완료 시). */
    void consumeAllUnused(UUID userId, TokenPurpose purpose, Instant at);
}
