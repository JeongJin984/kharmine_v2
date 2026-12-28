package com.kharmine.common.integrations.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class AesGcmMfaSecretCipherTest {

    private static final String KEY = "a".repeat(48);
    private final AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(KEY);
    private final UUID user = UUID.randomUUID();
    private final byte[] secret = {1, 2, 3, 4, 5};

    @Test
    void roundTripsWithAFreshNonceEachTime() {
        byte[] first = cipher.encrypt(user, secret);
        assertThat(cipher.decrypt(user, first)).hasValueSatisfying(value -> assertThat(value).isEqualTo(secret));
        assertThat(cipher.encrypt(user, secret)).isNotEqualTo(first);
    }

    @Test
    void refusesAnotherUserAnotherKeyAndTampering() {
        byte[] sealed = cipher.encrypt(user, secret);
        assertThat(cipher.decrypt(UUID.randomUUID(), sealed)).isEmpty();
        assertThat(new AesGcmMfaSecretCipher("b".repeat(48)).decrypt(user, sealed)).isEmpty();
        sealed[sealed.length - 1] ^= 1;
        assertThat(cipher.decrypt(user, sealed)).isEmpty();
        assertThat(cipher.decrypt(user, new byte[3])).isEmpty();
    }

    @Test
    void refusesAShortKeyWithoutShowingIt() {
        assertThatThrownBy(() -> new AesGcmMfaSecretCipher("short-key"))
                .hasMessageContaining("ADMIN_MFA_KEY_TOO_SHORT").hasMessageNotContaining("short-key");
    }
}
