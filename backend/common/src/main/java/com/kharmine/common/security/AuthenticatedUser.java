package com.kharmine.common.security;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.AuthenticatedPrincipal;

/**
 * 세션에 저장하는 인증 주체. api와 admin 프로세스가 같은 세션을 읽으므로 common에 둔다 (ARCH 6장).
 * 권한·계정 상태는 담지 않는다. 매 요청 DB에서 다시 읽는다.
 */
public record AuthenticatedUser(UUID userId, UUID sessionManagementId, Instant absoluteExpiresAt)
        implements AuthenticatedPrincipal, Serializable {

    private static final long serialVersionUID = 1L;

    /** Spring Session이 이 값을 PRINCIPAL_NAME으로 색인한다. */
    @Override
    public String getName() {
        return userId.toString();
    }
}
