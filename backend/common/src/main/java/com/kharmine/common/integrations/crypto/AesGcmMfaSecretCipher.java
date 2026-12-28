package com.kharmine.common.integrations.crypto;

import com.kharmine.common.application.identity.MfaSecretCipher;
import com.kharmine.common.domain.id.UuidV7;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** AES-256-GCM. 형식: 12바이트 nonce + 암호문·태그. 사용자 ID를 인증 데이터로 묶는다. */
public final class AesGcmMfaSecretCipher implements MfaSecretCipher {

    private static final int MIN_KEY_LENGTH = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    /** @param keyMaterial 무작위로 만든 32자 이상의 값 */
    public AesGcmMfaSecretCipher(String keyMaterial) {
        if (keyMaterial.length() < MIN_KEY_LENGTH) {
            throw new IllegalStateException("ADMIN_MFA_KEY_TOO_SHORT");
        }
        try {
            key = new SecretKeySpec(
                    MessageDigest.getInstance("SHA-256").digest(keyMaterial.getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public byte[] encrypt(UUID userId, byte[] secret) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, userId, nonce).doFinal(secret);
            byte[] out = Arrays.copyOf(nonce, NONCE_BYTES + sealed.length);
            System.arraycopy(sealed, 0, out, NONCE_BYTES, sealed.length);
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public Optional<byte[]> decrypt(UUID userId, byte[] ciphertext) {
        if (ciphertext.length <= NONCE_BYTES) {
            return Optional.empty();
        }
        try {
            return Optional.of(cipher(Cipher.DECRYPT_MODE, userId, Arrays.copyOf(ciphertext, NONCE_BYTES))
                    .doFinal(ciphertext, NONCE_BYTES, ciphertext.length - NONCE_BYTES));
        } catch (GeneralSecurityException e) {
            return Optional.empty();
        }
    }

    private Cipher cipher(int mode, UUID userId, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(UuidV7.toBytes(userId));
        return cipher;
    }
}
