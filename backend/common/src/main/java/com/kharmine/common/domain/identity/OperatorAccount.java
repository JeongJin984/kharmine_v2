package com.kharmine.common.domain.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * 운영자 계정 (ADR 0039). 관리자 페이지에만 로그인한다. 서비스 회원({@link UserAccount})과 별개의 계정이라
 * 같은 이메일이 양쪽에 있어도 서로 다른 사람으로 다룬다. 비밀번호 해시는 응답·로그에 넣지 않는다.
 */
public record OperatorAccount(
        UUID id,
        String email,
        String emailNormalized,
        String passwordHash,
        String name,
        AccountStatus status,
        int authorizationVersion,
        Instant lastLoginAt,
        Instant createdAt) {

    @Override
    public String toString() {
        // 실수로 로그에 찍혀도 이메일·해시가 나가지 않게 한다.
        return "OperatorAccount[id=" + id + ", status=" + status + "]";
    }
}
