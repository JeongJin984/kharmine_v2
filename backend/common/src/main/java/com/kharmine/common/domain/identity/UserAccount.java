package com.kharmine.common.domain.identity;

import java.time.Instant;
import java.util.UUID;

/** 사용자 계정. 비밀번호 해시는 응답·로그에 넣지 않는다. */
public record UserAccount(
        UUID id,
        String email,
        String emailNormalized,
        String passwordHash,
        String nickname,
        AccountStatus status,
        Instant communityRestrictedUntil,
        int authorizationVersion,
        int version,
        Instant createdAt) {

    @Override
    public String toString() {
        // 실수로 로그에 찍혀도 이메일·해시가 나가지 않게 한다.
        return "UserAccount[id=" + id + ", status=" + status + "]";
    }
}
