package com.kharmine.mcp.security;

import java.util.UUID;

/** AI 연결 키로 인증된 사용자. */
public record AiUser(UUID userId) {
}
