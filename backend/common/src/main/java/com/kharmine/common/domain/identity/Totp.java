package com.kharmine.common.domain.identity;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.OptionalLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** RFC 6238 TOTP: HMAC-SHA1, 30초, 6자리. 인증 앱이 공통으로 지원하는 기본값이다. */
public final class Totp {

    public static final int SECRET_BYTES = 20;
    private static final long STEP_SECONDS = 30;
    /** 휴대폰 시계 차이를 앞뒤 한 칸(30초)까지 받는다. */
    private static final int DRIFT_STEPS = 1;

    private Totp() {
    }

    public static long step(Instant at) {
        return Math.floorDiv(at.getEpochSecond(), STEP_SECONDS);
    }

    public static String code(byte[] secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
            int offset = hash[hash.length - 1] & 0xf;
            int binary = ByteBuffer.wrap(hash, offset, Integer.BYTES).getInt() & 0x7fffffff;
            String digits = Integer.toString(binary % 1_000_000);
            return "0".repeat(6 - digits.length()) + digits;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 코드가 맞으면 그 코드의 시간 칸. 같은 코드를 다시 쓰지 못하게 호출자가 저장한다. */
    public static OptionalLong matchingStep(byte[] secret, String code, Instant now) {
        long current = step(now);
        OptionalLong matched = OptionalLong.empty();
        for (long step = current - DRIFT_STEPS; step <= current + DRIFT_STEPS; step++) {
            if (MessageDigest.isEqual(
                    code(secret, step).getBytes(StandardCharsets.US_ASCII), code.getBytes(StandardCharsets.UTF_8))) {
                matched = OptionalLong.of(step);
            }
        }
        return matched;
    }
}
