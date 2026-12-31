package com.kharmine.core.api.portfolio;

import com.kharmine.common.application.identity.OneTimeTokens;
import com.kharmine.common.application.portfolio.PlanService;
import com.kharmine.common.application.portfolio.PlanService.DraftInput;
import com.kharmine.common.application.portfolio.PlanService.DraftView;
import com.kharmine.common.application.portfolio.PlanService.Published;
import com.kharmine.common.application.portfolio.PlanService.ReportView;
import com.kharmine.common.application.portfolio.PortfolioDeletionService;
import com.kharmine.common.application.portfolio.PortfolioHistoryService;
import com.kharmine.common.application.portfolio.PortfolioHistoryService.ReviewInput;
import com.kharmine.common.application.portfolio.PortfolioService;
import com.kharmine.common.application.portfolio.PortfolioService.PortfolioView;
import com.kharmine.common.application.portfolio.PortfolioService.SlotShare;
import com.kharmine.common.application.portfolio.PortfolioEvaluator;
import com.kharmine.common.application.portfolio.PortfolioStore.AllocationRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.support.Idempotency;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.PortfolioReturns;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.security.AuthenticatedUser;
import com.kharmine.common.application.portfolio.PortfolioReturnsService;
import com.kharmine.core.api.ApiResponse;
import com.kharmine.core.api.ApiResponses;
import com.kharmine.core.api.ApiSupport;
import com.kharmine.core.api.portfolio.PortfolioDtos.AllocateRequest;
import com.kharmine.core.api.portfolio.PortfolioDtos.AllocationResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.ChangeAllocationRequest;
import com.kharmine.core.api.portfolio.PortfolioDtos.CreateRequest;
import com.kharmine.core.api.portfolio.PortfolioDtos.DraftRequest;
import com.kharmine.core.api.portfolio.PortfolioDtos.DraftResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.HoldingResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.ItemResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.PlanDetailResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.PlanSummary;
import com.kharmine.core.api.portfolio.PortfolioDtos.PortfolioDetailResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.PortfolioResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.SharePreviewRequest;
import com.kharmine.core.api.portfolio.PortfolioDtos.SharePreviewResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.PublishedResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.ReportResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.ReviewRequest;
import com.kharmine.core.api.portfolio.PortfolioDtos.ReviewResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.SnapshotDetailResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.SnapshotResponse;
import com.kharmine.core.api.portfolio.PortfolioDtos.TargetRequest;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * 포트폴리오·배정·계획·점검·평가 이력 (REST_API 2.3). 소유자는 인증 주체에서만 정한다.
 * 계산과 합산은 유스케이스가 한다. 이 클래스의 GET은 저장된 값만 읽고 시세 제공자를 부르지 않는다.
 */
@RestController
@RequestMapping("/api/v1")
class PortfolioController {

    private static final Pattern DRAFT_ETAG = Pattern.compile("^\"draft-v(\\d{1,9})\"$");

    private final PortfolioService portfolios;
    private final PortfolioDeletionService deletions;
    private final PlanService plans;
    private final PortfolioHistoryService history;
    private final PortfolioReturnsService returns_;
    private final Idempotency idempotency;
    private final JsonMapper json;

    PortfolioController(
            PortfolioService portfolios, PortfolioDeletionService deletions, PlanService plans,
            PortfolioHistoryService history, PortfolioReturnsService returns_, Idempotency idempotency,
            JsonMapper json) {
        this.returns_ = returns_;
        this.portfolios = portfolios;
        this.deletions = deletions;
        this.plans = plans;
        this.history = history;
        this.idempotency = idempotency;
        this.json = json;
    }

    // --- 포트폴리오 ---

    @PostMapping("/portfolios")
    ResponseEntity<ApiResponse<PortfolioResponse>> create(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody CreateRequest body,
            HttpServletRequest request) {
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/portfolios", idempotencyKey, hash(body),
                () -> portfolios.create(user.userId(), body.name(), body.description()).id());
        // 다시 읽으면서 소유권을 다시 검사한다(재응답 포함).
        PortfolioView view = portfolios.get(user.userId(), outcome.resourceId());
        return ResponseEntity.created(URI.create("/api/v1/portfolios/" + view.portfolio().id()))
                .eTag(ApiSupport.etag(view.portfolio().version()))
                .body(ApiResponses.of(PortfolioResponse.of(view), request));
    }

    @GetMapping("/portfolios")
    ApiResponse<ApiResponses.Page<PortfolioResponse>> list(
            @AuthenticationPrincipal AuthenticatedUser user, HttpServletRequest request) {
        return ApiResponses.page(
                portfolios.list(user.userId()).stream().map(PortfolioResponse::of).toList(), request);
    }

    /**
     * 상세·현재 평가·계획 상태. {@code accountId}를 주면 그 계좌의 구성 자산만 목록에 남긴다.
     * 비중·이탈·총액은 필터와 무관하게 포트폴리오 전체 기준이다(필터가 분모를 바꾸지 않는다).
     */
    @GetMapping("/portfolios/{portfolioId}")
    ResponseEntity<ApiResponse<PortfolioDetailResponse>> detail(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestParam(required = false) String accountId,
            HttpServletRequest request) {
        PortfolioView view = portfolios.get(user.userId(), portfolioId);
        UUID account = ApiSupport.uuid(accountId, "accountId");
        List<HoldingResponse> holdings = view.evaluation().holdings().stream()
                .filter(holding -> account == null || account.equals(holding.holding().accountId()))
                .map(HoldingResponse::of)
                .toList();
        Set<String> shownKeys = holdings.stream().map(HoldingResponse::key).collect(Collectors.toSet());
        PortfolioReturns.Result returns = PortfolioEvaluator.returnsOf(view.evaluation().holdings());
        Map<TargetKey, BigDecimal> quantities = PortfolioEvaluator.quantitiesOf(view.evaluation().holdings());
        List<ItemResponse> items = view.evaluation().result().items().stream()
                .filter(item -> account == null || shownKeys.contains(item.key().text()))
                .map(item -> ItemResponse.of(
                        item, view.labels().get(item.key()), quantities.get(item.key()), returns.items().get(item.key())))
                .toList();
        boolean partial = account != null && holdings.size() < view.evaluation().holdings().size();
        DraftView draft = plans.draft(user.userId(), portfolioId);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(view.portfolio().version()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(
                        new PortfolioDetailResponse(
                                PortfolioResponse.of(view), items, holdings, partial, draft.draft().version(),
                                ApiSupport.decimal(returns_.realizedProfitKrw(user.userId(), portfolioId))),
                        request));
    }

    /** 이름·설명 변경(M). {@code {"status":"ARCHIVED"}}면 보관이고 되돌릴 수 없어 멱등키도 필요하다(I). */
    @PatchMapping(
            value = "/portfolios/{portfolioId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<PortfolioResponse>> update(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> changes,
            HttpServletRequest request) {
        int expectedVersion = ApiSupport.expectedVersion(ifMatch);
        if (changes.containsKey("status")) {
            idempotency.once(
                    user.userId(), "PATCH", "/portfolios/" + portfolioId, idempotencyKey,
                    hash(Map.of("changes", changes, "version", expectedVersion)),
                    () -> portfolios.update(user.userId(), portfolioId, expectedVersion, changes).id());
        } else {
            portfolios.update(user.userId(), portfolioId, expectedVersion, changes);
        }
        PortfolioView view = portfolios.get(user.userId(), portfolioId);
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(view.portfolio().version()))
                .body(ApiResponses.of(PortfolioResponse.of(view), request));
    }

    record DeleteRequest(String confirmName) {
    }

    /** 딸린 기록까지 지운다. 지금 이름을 다시 적어야 한다(M). 계좌와 거래는 그대로다. */
    @DeleteMapping("/portfolios/{portfolioId}")
    ResponseEntity<Void> delete(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody DeleteRequest body) {
        deletions.delete(user.userId(), portfolioId, ApiSupport.expectedVersion(ifMatch), body.confirmName());
        return ResponseEntity.noContent().build();
    }

    // --- 배정 ---

    @GetMapping("/portfolios/{portfolioId}/allocations")
    ApiResponse<ApiResponses.Page<AllocationResponse>> allocations(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestParam(required = false, defaultValue = "false") boolean active,
            HttpServletRequest request) {
        return ApiResponses.page(
                portfolios.allocations(user.userId(), portfolioId, active).stream()
                        .map(AllocationResponse::of)
                        .toList(),
                request);
    }

    /** 여러 슬롯 배정(원자적). 수량이 없으면 전량. 겹치면 409 ALLOCATION_CONFLICT, 남은 수량보다 많으면 422. */
    @PostMapping("/portfolios/{portfolioId}/allocations")
    ResponseEntity<ApiResponse<ApiResponses.Page<AllocationResponse>>> allocate(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody AllocateRequest body,
            HttpServletRequest request) {
        List<SlotShare> shares = new ArrayList<>();
        if (body.assetSlotIds() != null) {
            body.assetSlotIds().forEach(id -> shares.add(new SlotShare(requiredUuid(id, "assetSlotIds"), null)));
        }
        if (body.shares() != null) {
            body.shares().forEach(share -> shares.add(new SlotShare(
                    requiredUuid(share.assetSlotId(), "shares"), ApiSupport.decimal(share.quantity(), "quantity"))));
        }
        List<UUID> slotIds = shares.stream().map(SlotShare::assetSlotId).toList();
        idempotency.once(
                user.userId(), "POST", "/portfolios/" + portfolioId + "/allocations", idempotencyKey, hash(body),
                () -> {
                    portfolios.allocate(user.userId(), portfolioId, shares);
                    return portfolioId;
                });
        List<AllocationResponse> created = portfolios.allocations(user.userId(), portfolioId, true).stream()
                .filter(view -> slotIds.contains(view.allocation().assetSlotId()))
                .map(AllocationResponse::of)
                .toList();
        return ResponseEntity.created(URI.create("/api/v1/portfolios/" + portfolioId + "/allocations?active=true"))
                .body(ApiResponses.page(created, request));
    }

    /** 한 자산의 몫을 바꾸면 미배정에서 담는지, 줄이는지, 더 사야 하는지 알려 준다. 저장하지 않는다. */
    @PostMapping("/portfolios/{portfolioId}/allocations/previews")
    ApiResponse<SharePreviewResponse> previewShare(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestBody SharePreviewRequest body,
            HttpServletRequest request) {
        return ApiResponses.of(
                SharePreviewResponse.of(portfolios.previewShare(
                        user.userId(), portfolioId, requiredUuid(body.assetSlotId(), "assetSlotId"),
                        ApiSupport.decimal(body.quantity(), "quantity"))),
                request);
    }

    /** 본인의 다른 포트폴리오로 이동하거나 배정 수량을 바꾼다. 이전 배정은 이력으로 남는다. */
    @PatchMapping(
            value = "/allocations/{allocationId}",
            consumes = {"application/merge-patch+json", "application/json"})
    ResponseEntity<ApiResponse<AllocationResponse>> change(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID allocationId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ChangeAllocationRequest body,
            HttpServletRequest request) {
        int expectedVersion = ApiSupport.expectedVersion(ifMatch);
        boolean whole = Boolean.TRUE.equals(body.whole());
        if ((body.portfolioId() != null ? 1 : 0) + (body.quantity() != null ? 1 : 0) + (whole ? 1 : 0) != 1) {
            throw ApiSupport.invalid("portfolioId", "옮길 포트폴리오, 수량, 전량 중 하나만 지정해 주세요.");
        }
        UUID target = body.portfolioId() == null ? null : requiredUuid(body.portfolioId(), "portfolioId");
        BigDecimal quantity = ApiSupport.decimal(body.quantity(), "quantity");
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "PATCH", "/allocations/" + allocationId, idempotencyKey,
                hash(List.of(body, expectedVersion)),
                () -> (target != null
                                ? portfolios.move(user.userId(), allocationId, expectedVersion, target)
                                : portfolios.resize(user.userId(), allocationId, expectedVersion, quantity))
                        .id());
        AllocationRow moved = portfolios.allocation(user.userId(), outcome.resourceId());
        AllocationResponse response = portfolios.allocations(user.userId(), moved.portfolioId(), false).stream()
                .filter(view -> view.allocation().id().equals(moved.id()))
                .map(AllocationResponse::of)
                .findFirst()
                .orElseThrow();
        return ResponseEntity.ok()
                .eTag(ApiSupport.etag(moved.version()))
                .body(ApiResponses.of(response, request));
    }

    @DeleteMapping("/allocations/{allocationId}")
    ResponseEntity<Void> end(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID allocationId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
        portfolios.end(user.userId(), allocationId, ApiSupport.expectedVersion(ifMatch));
        return ResponseEntity.noContent().build();
    }

    // --- 계획 초안 ---

    @GetMapping("/portfolios/{portfolioId}/plan-draft")
    ResponseEntity<ApiResponse<DraftResponse>> draft(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID portfolioId,
            HttpServletRequest request) {
        return draftResponse(plans.draft(user.userId(), portfolioId), request);
    }

    /** 초안 전체 저장. 합계가 100이 아니어도 저장된다. */
    @PutMapping("/portfolios/{portfolioId}/plan-draft")
    ResponseEntity<ApiResponse<DraftResponse>> saveDraft(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestBody DraftRequest body,
            HttpServletRequest request) {
        List<Target> targets = new ArrayList<>();
        if (body.targets() != null) {
            for (TargetRequest target : body.targets()) {
                java.math.BigDecimal weight = ApiSupport.decimal(target.targetWeightPct(), "targets.targetWeightPct");
                if (weight == null) {
                    throw ApiSupport.invalid("targets.targetWeightPct", "목표 비중을 입력해 주세요.");
                }
                targets.add(new Target(
                        TargetKey.parse(target.key()), weight,
                        ApiSupport.decimal(target.tolerancePp(), "targets.tolerancePp")));
            }
        }
        DraftInput input = new DraftInput(
                body.basePlanVersionNumber(), targets,
                ApiSupport.decimal(body.defaultTolerancePp(), "defaultTolerancePp"), body.reportTitle(),
                body.reportSummary(), body.thesisMarkdown(), body.changeReason());
        return draftResponse(plans.saveDraft(user.userId(), portfolioId, draftVersion(ifMatch), input), request);
    }

    // --- 발행 버전 ---

    /** 계획 발행: 초안을 불변 계획 버전으로 만든다. If-Match는 초안의 ETag다. */
    @PostMapping("/portfolios/{portfolioId}/plans")
    ResponseEntity<ApiResponse<PublishedResponse>> publish(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest request) {
        int draftVersion = draftVersion(ifMatch);
        UUID[] recalculation = new UUID[1];
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/portfolios/" + portfolioId + "/plans", idempotencyKey,
                hash(Map.of("draftVersion", draftVersion)),
                () -> {
                    Published published = plans.publish(user.userId(), portfolioId, draftVersion);
                    recalculation[0] = published.recalculationRequestId();
                    return published.plan().id();
                });
        PlanVersionRow plan = plans.versions(user.userId(), portfolioId).stream()
                .filter(version -> version.id().equals(outcome.resourceId()))
                .findFirst()
                .orElseThrow(() -> new DomainException(ErrorCode.RESOURCE_NOT_FOUND, "요청한 항목을 찾을 수 없습니다."));
        return ResponseEntity.created(
                        URI.create("/api/v1/portfolios/" + portfolioId + "/plans/" + plan.versionNo()))
                .eTag("\"plan-v" + plan.versionNo() + "\"")
                .body(ApiResponses.of(
                        new PublishedResponse(plan.id(), plan.versionNo(), plan.effectiveFrom(), recalculation[0]),
                        request));
    }

    @GetMapping("/portfolios/{portfolioId}/plans")
    ApiResponse<ApiResponses.Page<PlanSummary>> versions(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID portfolioId,
            HttpServletRequest request) {
        return ApiResponses.page(
                plans.versions(user.userId(), portfolioId).stream().map(PlanSummary::of).toList(), request);
    }

    @GetMapping("/portfolios/{portfolioId}/plans/{versionNumber}")
    ResponseEntity<ApiResponse<PlanDetailResponse>> version(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @PathVariable int versionNumber,
            HttpServletRequest request) {
        return ResponseEntity.ok()
                .eTag("\"plan-v" + versionNumber + "\"")
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(
                        PlanDetailResponse.of(plans.version(user.userId(), portfolioId, versionNumber)), request));
    }

    /** 리포트 뷰어용 읽기 모델. 불변이지만 소유자 전용이라 공유 캐시에 두지 않는다. 시세를 부르지 않는다. */
    @GetMapping("/portfolios/{portfolioId}/plans/{versionNumber}/report")
    ResponseEntity<ApiResponse<ReportResponse>> report(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @PathVariable int versionNumber,
            HttpServletRequest request) {
        ReportView view = plans.report(user.userId(), portfolioId, versionNumber);
        return ResponseEntity.ok()
                .eTag("\"plan-v" + versionNumber + "\"")
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(ReportResponse.of(view), request));
    }

    // --- 점검 기록 ---

    @PostMapping("/portfolios/{portfolioId}/reviews")
    ResponseEntity<ApiResponse<ReviewResponse>> addReview(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ReviewRequest body,
            HttpServletRequest request) {
        ReviewInput input = new ReviewInput(
                body.planVersionNumber(), body.decision(), body.supportingEvidenceMarkdown(),
                body.opposingEvidenceMarkdown(), body.nextCheckAt(),
                ApiSupport.uuid(body.correctionOfReviewId(), "correctionOfReviewId"));
        Idempotency.Outcome outcome = idempotency.once(
                user.userId(), "POST", "/portfolios/" + portfolioId + "/reviews", idempotencyKey, hash(body),
                () -> history.addReview(user.userId(), portfolioId, input).id());
        ReviewResponse review =
                ReviewResponse.of(history.review(user.userId(), portfolioId, outcome.resourceId()));
        return ResponseEntity.created(URI.create("/api/v1/portfolios/" + portfolioId + "/reviews"))
                .body(ApiResponses.of(review, request));
    }

    @GetMapping("/portfolios/{portfolioId}/reviews")
    ApiResponse<ApiResponses.Page<ReviewResponse>> reviews(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID portfolioId,
            HttpServletRequest request) {
        return ApiResponses.page(
                history.reviews(user.userId(), portfolioId).stream().map(ReviewResponse::of).toList(), request);
    }

    // --- 평가 이력 ---

    @GetMapping("/portfolios/{portfolioId}/snapshots")
    ApiResponse<ApiResponses.Page<SnapshotResponse>> snapshots(
            @AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID portfolioId,
            HttpServletRequest request) {
        return ApiResponses.page(
                history.snapshots(user.userId(), portfolioId).stream().map(SnapshotResponse::of).toList(), request);
    }

    @GetMapping("/portfolios/{portfolioId}/snapshots/{snapshotId}")
    ApiResponse<SnapshotDetailResponse> snapshot(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID portfolioId,
            @PathVariable UUID snapshotId,
            HttpServletRequest request) {
        return ApiResponses.of(
                SnapshotDetailResponse.of(history.snapshot(user.userId(), portfolioId, snapshotId)), request);
    }

    // --- 내부 ---

    private ResponseEntity<ApiResponse<DraftResponse>> draftResponse(DraftView view, HttpServletRequest request) {
        return ResponseEntity.ok()
                .eTag(draftEtag(view.draft().version()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(ApiResponses.of(DraftResponse.of(view), request));
    }

    static String draftEtag(int version) {
        return "\"draft-v" + version + "\"";
    }

    /** 누락이면 428, 형식이 다르면 412. */
    static int draftVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new DomainException(ErrorCode.PRECONDITION_REQUIRED, "변경하려는 버전을 함께 보내야 합니다.");
        }
        Matcher matcher = DRAFT_ETAG.matcher(ifMatch.strip());
        if (!matcher.matches()) {
            throw new DomainException(
                    ErrorCode.VERSION_CONFLICT, "다른 곳에서 먼저 바뀌었습니다. 최신 내용을 확인한 뒤 다시 시도해 주세요.");
        }
        return Integer.parseInt(matcher.group(1));
    }

    private static UUID requiredUuid(String value, String field) {
        UUID id = ApiSupport.uuid(value, field);
        if (id == null) {
            throw ApiSupport.invalid(field, "식별자를 지정해 주세요.");
        }
        return id;
    }

    private String hash(Object body) {
        return OneTimeTokens.sha256Hex(json.writeValueAsString(body));
    }
}
