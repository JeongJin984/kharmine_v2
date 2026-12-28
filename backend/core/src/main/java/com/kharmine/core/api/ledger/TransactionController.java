package com.kharmine.core.api.ledger;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.application.ledger.LedgerService.Preview;
import com.kharmine.common.application.ledger.LedgerService.TransactionResult;
import com.kharmine.common.application.ledger.LedgerStore.EntryFilter;
import com.kharmine.common.application.ledger.LedgerStore.EntryPosition;
import com.kharmine.common.application.ledger.LedgerStore.EntryRow;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.ledger.EntryType;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import com.kharmine.core.api.ledger.LedgerDtos.HoldingResponse;
import com.kharmine.core.api.ledger.LedgerDtos.ImpactResponse;
import com.kharmine.core.api.ledger.LedgerDtos.PreviewResponse;
import com.kharmine.core.api.ledger.LedgerDtos.TransactionRequest;
import com.kharmine.core.api.ledger.LedgerDtos.TransactionResponse;
import com.kharmine.core.api.ledger.LedgerDtos.TransactionWriteResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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

/** 거래 원장 (REST_API 2.2). 정정·삭제는 새 리비전으로 남는다. 합산·검증은 유스케이스가 한다. */
@RestController
@RequestMapping("/api/v1/transactions")
class TransactionController {

    private static final String CREATE_ROUTE = "/transactions";

    private final LedgerService ledger;
    private final Idempotency idempotency;
    private final JsonMapper json;

    TransactionController(LedgerService ledger, Idempotency idempotency, JsonMapper json) {
        this.ledger = ledger;
        this.idempotency = idempotency;
        this.json = json;
    }

    /** 최신 리비전 목록. 기본 정렬은 거래일·입력 시각·ID 내림차순이고 cursor에 세 값을 모두 담는다. */
    @GetMapping
    ApiResponse<ApiResponses.Page<TransactionResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(required = false) String accountId,
            @RequestParam(required = false) String instrumentId,
            @RequestParam(required = false) String entryType,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor,
            HttpServletRequest request) {
        EntryFilter filter = new EntryFilter(
                ApiSupport.uuid(accountId, "accountId"),
                ApiSupport.uuid(instrumentId, "instrumentId"),
                ApiSupport.enumValue(EntryType.class, entryType, "entryType"),
                ApiSupport.date(from, "from"),
                ApiSupport.date(to, "to"));
        int size = ApiSupport.limit(limit);
        String binding = user.userId() + "|transactions|" + filter;
        EntryPosition after = cursor == null || cursor.isBlank() ? null : position(ApiSupport.decodeCursor(binding, cursor));

        // 다음 페이지가 있는지 보려고 하나 더 읽는다.
        List<EntryRow> rows = ledger.list(user.userId(), filter, after, size + 1);
        boolean hasMore = rows.size() > size;
        List<EntryRow> page = hasMore ? rows.subList(0, size) : rows;
        String next = null;
        if (hasMore) {
            EntryRow last = page.get(page.size() - 1);
            next = ApiSupport.encodeCursor(
                    binding, last.line().tradeDate() + "|" + last.createdAt() + "|" + last.entryId());
        }
        return ApiResponses.of(
                new ApiResponses.Page<>(views(page), next), request);
    }

    @PostMapping
    ResponseEntity<ApiResponse<TransactionWriteResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody TransactionRequest body,
            HttpServletRequest request) {
        String hash = OneTimeTokens.sha256Hex(json.writeValueAsString(body));
        // 처음 실행한 결과(변경된 보유)를 재응답에서도 돌려주기 위해 담아 둔다.
        TransactionResult[] fresh = new TransactionResult[1];
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", CREATE_ROUTE, idempotencyKey, hash, () -> {
                    fresh[0] = ledger.record(
                            user.userId(), body.toInput(), Boolean.TRUE.equals(body.depositShortfall()),
                            body.reductions(), body.destination());
                    return fresh[0].entry().entryId();
                });
        EntryRow entry = fresh[0] != null ? fresh[0].entry() : ledger.get(user.userId(), outcome.resourceId());
        List<HoldingResponse> changed = fresh[0] != null
                ? fresh[0].changedHoldings().stream().map(HoldingResponse::of).toList()
                : List.of();
        return ResponseEntity.created(URI.create("/api/v1/transactions/" + entry.entryId()))
                .eTag(ApiSupport.etag(entry.version()))
                .body(ApiResponses.of(
                        new TransactionWriteResponse(view(entry), changed, null), request));
    }

    /** 저장하지 않는다. */
    @PostMapping("/previews")
    ApiResponse<PreviewResponse> preview(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestBody TransactionRequest body,
            HttpServletRequest request) {
        Preview preview = ledger.preview(user.userId(), body.toInput(), body.reductions());
        return ApiResponses.of(
                new PreviewResponse(
                        ApiSupport.decimal(preview.resultingQuantity()),
                        ApiSupport.decimal(preview.resultingCash()),
                        preview.cashCurrency(),
                        ApiSupport.decimal(preview.tradeAmount()),
                        ApiSupport.decimal(preview.cashShortfall()),
                        ApiSupport.decimal(preview.cashNeededKrw()),
                        preview.fx() == null ? null : ApiSupport.decimal(preview.fx().value()),
                        preview.fx() == null ? null : preview.fx().asOf(),
                        preview.allocationImpacts().stream().map(ImpactResponse::of).toList()),
                request);
    }

    @PatchMapping(
            value = "/{entryId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<TransactionWriteResponse>> correct(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID entryId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody TransactionRequest body,
            HttpServletRequest request) {
        TransactionResult result =
                ledger.correct(user.userId(), entryId, ApiSupport.expectedVersion(ifMatch), body.toInput());
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(result.entry().version()))
                .body(ApiResponses.of(write(result), request));
    }

    @DeleteMapping("/{entryId}")
    ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID entryId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        ledger.delete(user.userId(), entryId, ApiSupport.expectedVersion(ifMatch));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{entryId}/revisions")
    ApiResponse<ApiResponses.Page<TransactionResponse>> revisions(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID entryId, HttpServletRequest request) {
        return ApiResponses.page(
                views(ledger.revisions(user.userId(), entryId)), request);
    }

    private List<TransactionResponse> views(List<EntryRow> entries) {
        var instruments = ledger.instrumentsOf(entries);
        return entries.stream().map(entry -> TransactionResponse.of(entry, instruments)).toList();
    }

    private TransactionResponse view(EntryRow entry) {
        return views(List.of(entry)).get(0);
    }

    private TransactionWriteResponse write(TransactionResult result) {
        return new TransactionWriteResponse(
                view(result.entry()),
                result.changedHoldings().stream().map(HoldingResponse::of).toList(),
                null);
    }

    private static EntryPosition position(String value) {
        String[] parts = value.split("\\|");
        try {
            if (parts.length == 3) {
                return new EntryPosition(LocalDate.parse(parts[0]), Instant.parse(parts[1]), UUID.fromString(parts[2]));
            }
        } catch (RuntimeException e) {
            // 아래에서 같은 오류로 처리한다.
        }
        throw ApiSupport.invalid("cursor", "cursor가 올바르지 않습니다.");
    }
}
