package com.kharmine.core.api.auth;

import com.kharmine.common.application.ailink.AiAccessKeyService;
import com.kharmine.common.application.ailink.AiAccessKeyService.Created;
import com.kharmine.common.application.ailink.AiAccessKeyService.KeyRow;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.common.security.Reauthentication;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 본인의 AI 연결 키 (REST_API 2.1, ADR 0031). 키로는 이 API에 들어올 수 없다(세션으로만 관리한다). */
@RestController
@RequestMapping("/api/v1/me/ai-keys")
class AiAccessKeyController {

    record AiKeyRequest(String name) {
    }

    record AiKeyResponse(UUID id, String name, String hint, Instant createdAt, Instant expiresAt, Instant lastUsedAt) {

        static AiKeyResponse of(KeyRow row) {
            return new AiKeyResponse(
                    row.id(), row.name(), row.hint(), row.createdAt(), row.expiresAt(), row.lastUsedAt());
        }
    }

    /** {@code key}는 이 응답에서만 볼 수 있다. */
    record AiKeyCreatedResponse(AiKeyResponse item, String key) {

        @Override
        public String toString() {
            return "AiKeyCreatedResponse[redacted]";
        }
    }

    private final AiAccessKeyService keys;
    private final Clock clock;

    AiAccessKeyController(AiAccessKeyService keys, Clock clock) {
        this.keys = keys;
        this.clock = clock;
    }

    @GetMapping
    ApiResponse<ApiResponses.Page<AiKeyResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        return ApiResponses.page(keys.list(user.userId()).stream().map(AiKeyResponse::of).toList(), request);
    }

    @PostMapping
    ResponseEntity<ApiResponse<AiKeyCreatedResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser user, @RequestBody AiKeyRequest body,
            HttpServletRequest request) {
        Reauthentication.require(request.getSession(false), clock);
        Created created = keys.create(user.userId(), body.name());
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(
                        new AiKeyCreatedResponse(AiKeyResponse.of(created.row()), created.key()), request));
    }

    @DeleteMapping("/{keyId}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID keyId) {
        keys.delete(user.userId(), keyId);
        return ResponseEntity.noContent().build();
    }
}
