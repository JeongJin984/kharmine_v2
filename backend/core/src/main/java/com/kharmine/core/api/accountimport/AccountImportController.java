package com.kharmine.core.api.accountimport;

import com.kharmine.common.application.accountimport.AccountImportService;
import com.kharmine.common.application.accountimport.AccountImportService.Preview;
import com.kharmine.common.application.accountimport.AccountImportService.PreviewHolding;
import com.kharmine.common.application.accountimport.AccountImportService.SaveHolding;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Broker;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Cash;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Credentials;
import com.kharmine.common.application.accountimport.BrokerAccountReader.Unsupported;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * 계좌 불러오기 (REST_API 2.2, ADR 0020). 요청 스레드에서 증권사를 부르는 유일한 곳이다.
 * 키를 큐에 넣으면 DB에 저장되므로 worker에 넘기지 않는다.
 */
@RestController
@RequestMapping("/api/v1")
class AccountImportController {

    /** 키가 로그나 오류에 찍히지 않게 {@code toString}을 막는다. */
    record PreviewRequest(String broker, String appKey, String appSecret) {
        @Override
        public String toString() {
            return "PreviewRequest[redacted]";
        }
    }

    record PreviewHoldingResponse(
            UUID instrumentId, String market, String symbol, String name, String currency, String quantity,
            String averageCost, Unsupported unsupportedReason) {

        static PreviewHoldingResponse of(PreviewHolding holding) {
            return new PreviewHoldingResponse(
                    holding.instrumentId(), holding.market(), holding.symbol(), holding.name(), holding.currency(),
                    ApiSupport.decimal(holding.quantity()), ApiSupport.decimal(holding.averageCost()),
                    holding.unsupported());
        }
    }

    record PreviewCashResponse(String currency, String amount) {
    }

    record PreviewResponse(
            Broker broker, List<PreviewHoldingResponse> holdings, List<PreviewCashResponse> cash,
            boolean overseasRead) {
    }

    record SaveHoldingRequest(String instrumentId, String quantity, String averageCost) {
    }

    record SaveCashRequest(String currency, String amount) {
    }

    record SaveRequest(String broker, String name, List<SaveHoldingRequest> holdings, List<SaveCashRequest> cash) {
    }

    record SaveResponse(UUID portfolioId) {
    }

    private final AccountImportService imports;
    private final Idempotency idempotency;
    private final JsonMapper json;

    AccountImportController(AccountImportService imports, Idempotency idempotency, JsonMapper json) {
        this.imports = imports;
        this.idempotency = idempotency;
        this.json = json;
    }

    /** 증권사 잔고를 읽어 보여 주기만 한다. 멱등키를 받지 않는다(키의 해시도 저장하지 않기 위해서다). */
    @PostMapping("/account-imports/preview")
    ResponseEntity<ApiResponse<PreviewResponse>> preview(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody PreviewRequest body,
            HttpServletRequest request) {
        Preview preview = imports.preview(
                user.userId(), ApiSupport.enumValue(Broker.class, body.broker(), "broker"),
                new Credentials(strip(body.appKey()), strip(body.appSecret())));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(
                        new PreviewResponse(
                                preview.broker(),
                                preview.holdings().stream().map(PreviewHoldingResponse::of).toList(),
                                preview.cash().stream()
                                        .map(cash -> new PreviewCashResponse(
                                                cash.currency(), ApiSupport.decimal(cash.amount())))
                                        .toList(),
                                preview.overseasRead()),
                        request));
    }

    /** 불러온 보유를 계좌 하나와 포트폴리오 하나로 저장한다. 키는 받지 않는다. */
    @PostMapping("/account-imports")
    ResponseEntity<ApiResponse<SaveResponse>> save(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody SaveRequest body,
            HttpServletRequest request) {
        Broker broker = ApiSupport.enumValue(Broker.class, body.broker(), "broker");
        List<SaveHolding> holdings = body.holdings() == null ? List.of() : body.holdings().stream()
                .map(holding -> new SaveHolding(
                        ApiSupport.uuid(holding.instrumentId(), "instrumentId"),
                        ApiSupport.decimal(holding.quantity(), "quantity"),
                        ApiSupport.decimal(holding.averageCost(), "averageCost")))
                .toList();
        List<Cash> cash = body.cash() == null ? List.of() : body.cash().stream()
                .map(item -> new Cash(item.currency(), ApiSupport.decimal(item.amount(), "amount")))
                .toList();
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/account-imports", idempotencyKey,
                OneTimeTokens.sha256Hex(json.writeValueAsString(body)),
                () -> imports.save(user.userId(), broker, body.name(), holdings, cash));
        return ResponseEntity.created(URI.create("/api/v1/portfolios/" + outcome.resourceId()))
                .body(ApiResponses.of(new SaveResponse(outcome.resourceId()), request));
    }

    private static String strip(String value) {
        return value == null ? null : value.strip();
    }
}
