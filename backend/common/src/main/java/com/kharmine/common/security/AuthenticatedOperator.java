package com.kharmine.common.security;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.AuthenticatedPrincipal;

/**
 * 관리자 페이지 세션에 저장하는 인증 주체 (ADR 0039). 회원의 {@link AuthenticatedUser}와 종류가 달라, 회원 세션을
 * 관리자 페이지에 가져와도 로그인한 것으로 보지 않는다. 권한·계정 상태는 담지 않는다. 매 요청 DB에서 다시 읽는다.
 */
public record AuthenticatedOperator(UUID operatorId, UUID sessionManagementId, Instant absoluteExpiresAt)
        implements AuthenticatedPrincipal, Serializable {

    private static final long serialVersionUID = 1L;

    @Override
    public String getName() {
        return "operator:" + operatorId;
    }
}
