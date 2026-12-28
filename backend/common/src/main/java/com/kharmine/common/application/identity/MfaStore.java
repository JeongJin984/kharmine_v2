package com.kharmine.common.application.identity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 2단계 인증 등록과 복구 코드 저장소. */
public interface MfaStore {

    boolean isEnrolled(UUID userId);

    Optional<byte[]> findSecret(UUID userId);

    /** 등록을 새로 만든다. 이미 있으면 아무것도 바꾸지 않고 false(동시 등록은 하나만 성공한다). */
    boolean insert(UUID userId, byte[] secretCiphertext, long usedStep, List<String> recoveryCodeHashes, Instant at);

    /** 등록과 복구 코드를 모두 지운다. */
    boolean delete(UUID userId);

    /** 이 시간 칸의 코드를 쓴 것으로 표시한다. 같은 칸이나 이전 칸이 이미 쓰였으면 false. */
    boolean consumeStep(UUID userId, long step);

    /** 아직 쓰지 않은 복구 코드면 쓴 것으로 표시하고 true. */
    boolean consumeRecoveryCode(UUID userId, String codeHash, Instant at);

    int unusedRecoveryCodes(UUID userId);
}
