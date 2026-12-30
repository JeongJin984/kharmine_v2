package com.kharmine.core.api.auth;

import com.kharmine.common.application.accountimport.AccountImportService;
import com.kharmine.common.application.identity.AccountService;
import com.kharmine.common.application.identity.AccountService.Profile;
import com.kharmine.common.application.identity.SessionService;
import com.kharmine.common.application.identity.WithdrawalService;
import com.kharmine.common.application.identity.WithdrawalService.RequestRow;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.identity.AccountStatus;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.common.security.Reauthentication;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.time.Clock;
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
import org.springframework.web.bind.annotation.PostMapping;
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
            /** 계좌 불러오기가 이 환경에서 켜져 있는지(ADR 0020). 꺼져 있으면 화면은 그 버튼을 그리지 않는다. */
            boolean accountImportEnabled,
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

    /** 접수 결과. 세션이 바로 끝나므로 이후 진행 상태는 사용자가 조회할 수 없다. */
    record WithdrawalResponse(UUID withdrawalRequestId, String status, Instant requestedAt) {
    }

    private final AccountService accounts;
    private final SessionService sessions;
    private final WithdrawalService withdrawals;
    private final AccountImportService accountImports;
    private final Clock clock;

    MeController(
            AccountService accounts, SessionService sessions, WithdrawalService withdrawals,
            AccountImportService accountImports, Clock clock) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.withdrawals = withdrawals;
        this.accountImports = accountImports;
        this.clock = clock;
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

    /** 탈퇴 (AUTH-07). 최근 재인증이 필요하다(R). 접수하면 이 요청의 세션을 포함한 모든 세션이 끝난다. */
    @PostMapping("/withdrawal-requests")
    ResponseEntity<ApiResponse<WithdrawalResponse>> withdraw(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Reauthentication.require(session, clock);
        RequestRow accepted = withdrawals.request(user.userId(), idempotencyKey, RequestIdFilter.current(request));
        // 응답이 끝날 때 이 세션이 다시 저장되지 않게 한다.
        session.invalidate();
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/me/jobs/" + accepted.jobRequestId()))
                .body(ApiResponses.of(
                        new WithdrawalResponse(accepted.id(), accepted.status(), accepted.requestedAt()), request));
    }

    private ResponseEntity<ApiResponse<MeResponse>> respond(Profile profile, HttpServletRequest request) {
        var account = profile.account();
        MeResponse body = new MeResponse(
                account.id(),
                account.email(),
                account.nickname(),
                account.status(),
                account.communityRestrictedUntil(),
                List.copyOf(new TreeSet<>(profile.permissions())),
                accountImports.enabled(),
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
