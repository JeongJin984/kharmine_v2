package com.kharmine.common.application.identity;

import java.util.Optional;
import java.util.UUID;

/** 2단계 인증 비밀의 암호화. 암호문은 사용자에 묶여 다른 사용자의 행으로 옮기면 풀리지 않는다. */
public interface MfaSecretCipher {

    byte[] encrypt(UUID userId, byte[] secret);

    /** 키가 바뀌었거나 값이 손상되었으면 비어 있다. */
    Optional<byte[]> decrypt(UUID userId, byte[] ciphertext);
}
