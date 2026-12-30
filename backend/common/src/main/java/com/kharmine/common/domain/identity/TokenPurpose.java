package com.kharmine.common.domain.identity;

import java.time.Duration;

/**
 * 일회용 토큰 종류와 수명 (SPEC 5장). 운영자가 내서 직접 전달하는 비밀번호 설정 링크 하나뿐이다(ADR 0036).
 * 사람이 전달하는 시간을 고려해 24시간이다.
 */
public enum TokenPurpose {
    PASSWORD_RESET(Duration.ofHours(24));

    private final Duration lifetime;

    TokenPurpose(Duration lifetime) {
        this.lifetime = lifetime;
    }

    public Duration lifetime() {
        return lifetime;
    }
}
