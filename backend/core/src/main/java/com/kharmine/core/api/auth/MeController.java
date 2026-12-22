package com.kharmine.core.api.auth;

import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.AccountService.Profile;
import com.kharmine.common.application.identity.SessionService;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 본인 프로필과 본인 세션 (REST_API 2.1). 대상 사용자는 항상 인증 주체에서만 정한다. */
@RestController
@RequestMapping("/api/v1/me")
class MeController {

    private static final Pattern ETAG = Pattern.compile("^\"v(\\d{1,9})\"$");

    record MeResponse(
            UUID id,
            String email,
            String nickname,
            AccountStatus accountStatus,
            Instant communityRestrictedUntil,
            List<String> permissions,
            int version) {
    }

    record NicknamePatch(String nickname) {
    }

    record SessionResponse(
            UUID sessionManagementId,
            boolean current,
            Instant authenticatedAt,
            Instant lastSeenAt,
            String maskedIp,
            String userAgentSummary) {
    }

    private final AccountService accounts;
    private final SessionService sessions;

    MeController(AccountService accounts, SessionService sessions) {
        this.accounts = accounts;
        this.sessions = sessions;
    }

    @GetMapping
    ResponseEntity<ApiResponse<MeResponse>> me(
            @AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        return respond(accounts.profile(user.userId()), request);
    }

    @PatchMapping(consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<MeResponse>> changeNickname(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody NicknamePatch body,
            HttpServletRequest request) {
        int expectedVersion = expectedVersion(ifMatch);
        return respond(accounts.changeNickname(user.userId(), expectedVersion, body.nickname()), request);
    }

    @GetMapping("/sessions")
    ApiResponse<ApiResponses.Page<SessionResponse>> sessions(
            @AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        List<SessionResponse> items = sessions.listOwn(user.userId()).stream()
                .map(activity -> new SessionResponse(
                        activity.managementId(),
                        activity.managementId().equals(user.sessionManagementId()),
                        activity.authenticatedAt(),
                        activity.lastSeenAt(),
                        activity.maskedIp(),
                        activity.userAgentSummary()))
                .toList();
        return ApiResponses.page(items, request);
    }

    /** 남의 세션 ID는 404 (존재 여부를 숨긴다). */
    @DeleteMapping("/sessions/{sessionManagementId}")
    ResponseEntity<Void> terminate(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID sessionManagementId) {
        sessions.terminateOwn(user.userId(), sessionManagementId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/sessions")
    ResponseEntity<Void> terminateOthers(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String scope,
            HttpServletRequest request) {
        if (!"others".equals(scope)) {
            throw new DomainException(ErrorCode.INVALID_REQUEST, "scope=others만 사용할 수 있습니다.");
        }
        sessions.terminateOthers(user.userId(), request.getSession().getId());
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<ApiResponse<MeResponse>> respond(Profile profile, HttpServletRequest request) {
        var account = profile.account();
        MeResponse body = new MeResponse(
                account.id(),
                account.email(),
                account.nickname(),
                account.status(),
                account.communityRestrictedUntil(),
                List.copyOf(new TreeSet<>(profile.permissions())),
                account.version());
        return ResponseEntity.ok()
                .eTag("\"v" + account.version() + "\"")
                .body(ApiResponses.of(body, request));
    }

    private static int expectedVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new DomainException(ErrorCode.PRECONDITION_REQUIRED, "변경하려는 버전을 함께 보내야 합니다.");
        }
        Matcher matcher = ETAG.matcher(ifMatch.strip());
        if (!matcher.matches()) {
            throw new DomainException(
                    ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
        }
        return Integer.parseInt(matcher.group(1));
    }
}
