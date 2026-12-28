package com.kharmine.core.api.ledger;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.ledger.AssetAccountService;
import com.kharmine.common.application.ledger.AssetAccountService.AccountDetail;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerStore.AccountRow;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.ledger.AssetAccountStatus;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.common.security.Reauthentication;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import com.kharmine.core.api.ledger.LedgerDtos.AccountDetailResponse;
import com.kharmine.core.api.ledger.LedgerDtos.AccountRequest;
import com.kharmine.core.api.ledger.LedgerDtos.AccountResponse;
import com.kharmine.core.api.ledger.LedgerDtos.HoldingResponse;
import com.kharmine.core.api.ledger.LedgerDtos.InstrumentResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import tools.jackson.databind.json.JsonMapper;

/** 기록용 계좌와 종목 검색 (REST_API 2.2). 소유자는 인증 주체에서만 정한다. 계산은 유스케이스가 한다. */
@RestController
@RequestMapping("/api/v1")
class AccountController {

    private static final String CREATE_ROUTE = "/accounts";

    private final AssetAccountService accounts;
    private final LedgerService ledger;
    private final Idempotency idempotency;
    private final JsonMapper json;
    private final Clock clock;

    AccountController(
            AssetAccountService accounts, LedgerService ledger, Idempotency idempotency, JsonMapper json, Clock clock) {
        this.accounts = accounts;
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.json = json;
        this.clock = clock;
    }

    @GetMapping("/accounts")
    ApiResponse<ApiResponses.Page<AccountResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String status,
            HttpServletRequest request) {
        AssetAccountStatus filter = ApiSupport.enumValue(AssetAccountStatus.class, status, "status");
        return ApiResponses.page(
                accounts.list(user.userId(), filter).stream().map(AccountResponse::of).toList(), request);
    }

    @PostMapping("/accounts")
    ResponseEntity<ApiResponse<AccountResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody AccountRequest body,
            HttpServletRequest request) {
        String hash = OneTimeTokens.sha256Hex(json.writeValueAsString(body));
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", CREATE_ROUTE, idempotencyKey, hash,
                () -> accounts.create(user.userId(), body.name(), body.institutionLabel(), body.memo(),
                                body.tradeAffectsCashDefault())
                        .id());
        // 다시 읽으면서 소유권을 다시 검사한다(재응답 포함).
        AccountRow account = accounts.detail(user.userId(), outcome.resourceId()).account();
        return ResponseEntity.created(URI.create("/api/v1/accounts/" + account.id()))
                .eTag(ApiSupport.etag(account.version()))
                .body(ApiResponses.of(AccountResponse.of(account), request));
    }

    @GetMapping("/accounts/{accountId}")
    ResponseEntity<ApiResponse<AccountDetailResponse>> detail(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            HttpServletRequest request) {
        AccountDetail detail = accounts.detail(user.userId(), accountId);
        AccountDetailResponse body = new AccountDetailResponse(
                AccountResponse.of(detail.account()),
                detail.holdings().stream().map(HoldingResponse::of).toList(),
                detail.lastEntryDate());
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(detail.account().version()))
                .body(ApiResponses.of(body, request));
    }

    @PatchMapping(
            value = "/accounts/{accountId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<AccountResponse>> update(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody Map<String, Object> changes,
            HttpServletRequest request) {
        AccountRow updated = accounts.update(user.userId(), accountId, ApiSupport.expectedVersion(ifMatch), changes);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(updated.version()))
                .body(ApiResponses.of(AccountResponse.of(updated), request));
    }

    /** 거래 이력까지 지운다. 최근 재인증이 필요하다(R). */
    @DeleteMapping("/accounts/{accountId}")
    ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            HttpServletRequest request) {
        int expectedVersion = ApiSupport.expectedVersion(ifMatch);
        // 남의 계좌는 재인증 여부와 무관하게 404다(존재 여부를 숨긴다).
        accounts.detail(user.userId(), accountId);
        Reauthentication.require(request.getSession(false), clock);
        accounts.delete(user.userId(), accountId, expectedVersion);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/asset-slots")
    ApiResponse<ApiResponses.Page<HoldingResponse>> slots(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String accountId,
            HttpServletRequest request) {
        List<HoldingResponse> items = ledger.holdings(user.userId(), ApiSupport.uuid(accountId, "accountId")).stream()
                .map(HoldingResponse::of)
                .toList();
        return ApiResponses.page(items, request);
    }

    @GetMapping("/instruments")
    ApiResponse<ApiResponses.Page<InstrumentResponse>> instruments(
            @RequestParam(required = false) String market,
            @RequestParam(required = false, name = "q") String query,
            @RequestParam(required = false) Integer limit,
            HttpServletRequest request) {
        return ApiResponses.page(
                ledger.searchInstruments(market, query, ApiSupport.limit(limit)).stream()
                        .map(InstrumentResponse::of)
                        .toList(),
                request);
    }
}
