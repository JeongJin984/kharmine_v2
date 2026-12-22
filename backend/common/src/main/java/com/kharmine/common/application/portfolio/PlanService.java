package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.ledger.LedgerStore;
import com.kharmine.common.application.portfolio.PortfolioService.ItemLabel;
import com.kharmine.common.application.portfolio.PortfolioStore.DraftRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.report.ReportObjects;
import com.kharmine.common.application.report.ReportObjects.Reserved;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.report.ReportRules;
import com.kharmine.common.domain.report.ReportRules.OutlineEntry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 계획 초안과 발행 (SPEC 8장). 발행 = 목표·허용폭·투자 논리 리포트·사유를 하나의 불변 버전으로 저장.
 *
 * <p>발행 순서(DB 6.1): 본문 파일 예약(커밋) → 저장소 업로드 → 한 트랜잭션에서 계획 버전 생성·파일 연결·재계산 요청.
 * 업로드 동안에는 DB 잠금을 잡지 않는다. 업로드가 실패하면 계획 버전도 재계산 요청도 생기지 않는다.
 */
@Service
public class PlanService {

    public static final String FIRST_CHANGE_REASON = "최초 계획 수립";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record DraftInput(
            Integer basePlanVersionNumber,
            List<Target> targets,
            BigDecimal defaultTolerancePp,
            String reportTitle,
            String reportSummary,
            String thesisMarkdown,
            String changeReason) {
    }

    public record DraftView(
            DraftRow draft, Integer basePlanVersionNumber, List<Target> targets, BigDecimal targetWeightSum,
            Map<TargetKey, ItemLabel> labels) {
    }

    public record Published(PlanVersionRow plan, UUID recalculationRequestId) {
    }

    /** 편집·복원용 원문. */
    public record PlanDetail(
            PlanVersionRow plan, List<Target> targets, String thesisMarkdown, Map<TargetKey, ItemLabel> labels) {
    }

    /** 리포트 뷰어용 읽기 모델. 시세·평가액·현재 비중·이탈은 없다. */
    public record ReportView(
            PortfolioRow portfolio,
            PlanVersionRow plan,
            String thesisMarkdown,
            List<OutlineEntry> outline,
            List<Target> targets,
            Map<TargetKey, ItemLabel> labels,
            Integer previousVersionNumber,
            Integer nextVersionNumber) {
    }

    private final PortfolioStore store;
    private final PortfolioService portfolios;
    private final LedgerStore ledger;
    private final ReportObjects objects;
    private final RecalculationRequests recalculations;
    private final TransactionTemplate tx;
    private final Ids ids;
    private final Clock clock;

    public PlanService(
            PortfolioStore store,
            PortfolioService portfolios,
            LedgerStore ledger,
            ReportObjects objects,
            RecalculationRequests recalculations,
            TransactionTemplate tx,
            Ids ids,
            Clock clock) {
        this.store = store;
        this.portfolios = portfolios;
        this.ledger = ledger;
        this.objects = objects;
        this.recalculations = recalculations;
        this.tx = tx;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 초안 ---

    @Transactional(readOnly = true)
    public DraftView draft(UUID ownerUserId, UUID portfolioId) {
        portfolios.row(ownerUserId, portfolioId);
        return draftView(store.findDraft(portfolioId).orElseThrow(PortfolioService::notFound));
    }

    /** 초안 전체 저장. 합계가 100이 아니어도, 제목이 없어도 저장된다. */
    @Transactional
    public DraftView saveDraft(UUID ownerUserId, UUID portfolioId, int expectedVersion, DraftInput input) {
        PortfolioRow portfolio = store.lockPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
        PortfolioService.requireNotArchived(portfolio);
        DraftRow current = store.lockDraft(portfolioId).orElseThrow(PortfolioService::notFound);
        if (current.version() != expectedVersion) {
            throw PortfolioService.versionConflict();
        }

        List<Target> targets = input.targets() == null ? List.of() : input.targets();
        BigDecimal tolerance =
                input.defaultTolerancePp() == null ? PlanTargets.DEFAULT_TOLERANCE_PP : input.defaultTolerancePp();
        PlanTargets.validateDraft(targets, tolerance);
        for (Target target : targets) {
            // 미보유 종목도 되지만 카탈로그에는 있어야 한다.
            if (target.key().kind() == SlotKind.SECURITY
                    && ledger.findInstrument(target.key().instrumentId()).isEmpty()) {
                throw PortfolioService.invalid("targets.key", "카탈로그에 없는 종목입니다.");
            }
        }
        String title = blankToNull(input.reportTitle());
        String summary = blankToNull(input.reportSummary());
        String body = input.thesisMarkdown() == null ? "" : input.thesisMarkdown();
        ReportRules.validateDraft(title, summary, body);
        String reason = blankToNull(input.changeReason());
        if (reason != null && ReportRules.length(reason) > 500) {
            throw PortfolioService.invalid("changeReason", "변경 사유는 500자까지 입력할 수 있습니다.");
        }
        UUID basePlanVersionId = current.basePlanVersionId();
        if (input.basePlanVersionNumber() != null) {
            basePlanVersionId = store.findPlanVersion(portfolioId, input.basePlanVersionNumber())
                    .orElseThrow(() -> PortfolioService.invalid("basePlanVersionNumber", "없는 계획 버전입니다."))
                    .id();
        }

        DraftRow updated = new DraftRow(
                portfolioId, basePlanVersionId, targetsJson(targets), title, summary, body, reason, tolerance,
                expectedVersion + 1, clock.instant());
        if (!store.updateDraft(updated, expectedVersion)) {
            throw PortfolioService.versionConflict();
        }
        return draftView(updated);
    }

    // --- 발행 ---

    /**
     * 초안을 불변 계획 버전으로 발행한다.
     *
     * @param expectedDraftVersion 발행하려는 초안의 버전(ETag). 그 사이 초안이 바뀌었으면 발행하지 않는다
     */
    public Published publish(UUID ownerUserId, UUID portfolioId, int expectedDraftVersion) {
        // 1) 잠금 없이 읽어 검증한다. 틀린 초안 때문에 파일을 올리지 않는다.
        DraftRow draft = tx.execute(status -> {
            PortfolioRow portfolio = portfolios.row(ownerUserId, portfolioId);
            PortfolioService.requireNotArchived(portfolio);
            DraftRow found = store.findDraft(portfolioId).orElseThrow(PortfolioService::notFound);
            if (found.version() != expectedDraftVersion) {
                throw PortfolioService.versionConflict();
            }
            validateForPublish(found, portfolio.currentPlanVersionId() == null);
            return found;
        });
        String body = draft.thesisMarkdown() == null ? "" : draft.thesisMarkdown();

        // 2) 파일 예약(커밋) → 업로드. 실패하면 503이고 계획 버전은 생기지 않는다.
        Reserved reserved = objects.reserve(ownerUserId, "plan", body);
        objects.upload(reserved);

        // 3) 한 트랜잭션: 초안 버전을 다시 확인하고 계획 버전·목표·파일 연결·재계산 요청을 함께 저장한다.
        //    여기서 실패하면 파일은 PENDING으로 남아 정리 작업이 지운다.
        return tx.execute(status -> {
            PortfolioRow portfolio =
                    store.lockPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
            PortfolioService.requireNotArchived(portfolio);
            // 잠금 읽기: 업로드하는 동안 다른 요청이 초안을 바꾸거나 먼저 발행했는지 지금 값으로 확인한다.
            DraftRow locked = store.lockDraft(portfolioId).orElseThrow(PortfolioService::notFound);
            if (locked.version() != expectedDraftVersion) {
                throw PortfolioService.versionConflict();
            }
            boolean first = portfolio.currentPlanVersionId() == null;
            Instant now = clock.instant();
            List<Target> targets = parseTargets(locked.targetsJson());
            PlanVersionRow plan = new PlanVersionRow(
                    ids.next(),
                    portfolioId,
                    store.nextPlanVersionNo(portfolioId),
                    now,
                    locked.defaultTolerancePp(),
                    locked.reportTitle().strip(),
                    locked.reportSummary(),
                    reserved.objectKey(),
                    reserved.sha256(),
                    ReportRules.length(body),
                    outlineJson(ReportRules.outline(body)),
                    ReportRules.readingMinutes(body),
                    first && locked.changeReason() == null ? FIRST_CHANGE_REASON : locked.changeReason(),
                    ownerUserId);
            store.insertPlanVersion(plan, targets);
            objects.attach(reserved);
            store.setCurrentPlan(portfolioId, plan.id(), now);
            // 초안은 방금 발행한 버전에서 이어 간다. 변경 사유는 다음 발행 때 새로 적는다.
            DraftRow next = new DraftRow(
                    portfolioId, plan.id(), locked.targetsJson(), locked.reportTitle(), locked.reportSummary(), body,
                    null, locked.defaultTolerancePp(), expectedDraftVersion + 1, now);
            if (!store.updateDraft(next, expectedDraftVersion)) {
                throw PortfolioService.versionConflict();
            }
            UUID requestId = recalculations.forPortfolio(portfolioId, ownerUserId);
            return new Published(plan, requestId);
        });
    }

    private void validateForPublish(DraftRow draft, boolean first) {
        PlanTargets.requirePublishable(parseTargets(draft.targetsJson()), draft.defaultTolerancePp());
        ReportRules.requirePublishable(draft.reportTitle(), draft.reportSummary(), draft.thesisMarkdown());
        String reason = draft.changeReason();
        if (!first && (reason == null || ReportRules.length(reason.strip()) < 5)) {
            throw PortfolioService.invalid("changeReason", "변경 사유를 5자 이상 적어 주세요.");
        }
    }

    // --- 발행 버전 ---

    @Transactional(readOnly = true)
    public List<PlanVersionRow> versions(UUID ownerUserId, UUID portfolioId) {
        portfolios.row(ownerUserId, portfolioId);
        return store.listPlanVersions(portfolioId);
    }

    public PlanDetail version(UUID ownerUserId, UUID portfolioId, int versionNumber) {
        PlanVersionRow plan = requirePlan(ownerUserId, portfolioId, versionNumber);
        List<Target> targets = store.targetsOf(plan.id());
        // 소유권 확인 뒤에 저장소를 읽는다.
        String body = objects.read(plan.bodyObjectKey(), plan.bodySha256());
        return new PlanDetail(plan, targets, body, labels(targets));
    }

    public ReportView report(UUID ownerUserId, UUID portfolioId, int versionNumber) {
        PortfolioRow portfolio = portfolios.row(ownerUserId, portfolioId);
        PlanVersionRow plan = requirePlan(ownerUserId, portfolioId, versionNumber);
        List<Target> targets = store.targetsOf(plan.id());
        Integer previous = store.findPlanVersion(portfolioId, versionNumber - 1).map(PlanVersionRow::versionNo)
                .orElse(null);
        Integer next = store.findPlanVersion(portfolioId, versionNumber + 1).map(PlanVersionRow::versionNo)
                .orElse(null);
        String body = objects.read(plan.bodyObjectKey(), plan.bodySha256());
        return new ReportView(
                portfolio, plan, body, parseOutline(plan.outlineJson()), targets, labels(targets), previous, next);
    }

    /** 현재 계획의 요약(리포트 목록 맨 위 고정 카드). 저장소를 읽지 않는다. */
    @Transactional(readOnly = true)
    public PlanVersionRow currentPlan(PortfolioRow portfolio) {
        return portfolio.currentPlanVersionId() == null
                ? null
                : store.findPlanVersionById(portfolio.currentPlanVersionId()).orElse(null);
    }

    private PlanVersionRow requirePlan(UUID ownerUserId, UUID portfolioId, int versionNumber) {
        portfolios.row(ownerUserId, portfolioId);
        return store.findPlanVersion(portfolioId, versionNumber).orElseThrow(PortfolioService::notFound);
    }

    // --- 변환 ---

    private DraftView draftView(DraftRow draft) {
        List<Target> targets = parseTargets(draft.targetsJson());
        Integer base = draft.basePlanVersionId() == null
                ? null
                : store.findPlanVersionById(draft.basePlanVersionId()).map(PlanVersionRow::versionNo).orElse(null);
        return new DraftView(draft, base, targets, PlanTargets.sum(targets), labels(targets));
    }

    private Map<TargetKey, ItemLabel> labels(List<Target> targets) {
        Map<TargetKey, ItemLabel> labels = new LinkedHashMap<>();
        targets.forEach(target -> labels.put(target.key(), portfolios.label(target.key())));
        return labels;
    }

    static String targetsJson(List<Target> targets) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Target target : targets) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", target.key().text());
            // 숫자는 문자열로 둔다(부동소수로 바뀌지 않게).
            row.put("targetWeightPct", target.weightPct().toPlainString());
            row.put("tolerancePp", target.tolerancePp() == null ? null : target.tolerancePp().toPlainString());
            rows.add(row);
        }
        return JSON.writeValueAsString(rows);
    }

    static List<Target> parseTargets(String json) {
        List<Target> targets = new ArrayList<>();
        for (JsonNode node : JSON.readTree(json)) {
            JsonNode tolerance = node.path("tolerancePp");
            targets.add(new Target(
                    TargetKey.parse(node.path("key").asString()),
                    new BigDecimal(node.path("targetWeightPct").asString()),
                    tolerance.isNull() || tolerance.isMissingNode() ? null : new BigDecimal(tolerance.asString())));
        }
        return targets;
    }

    public static String outlineJson(List<OutlineEntry> outline) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (OutlineEntry entry : outline) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("level", entry.level());
            row.put("text", entry.text());
            row.put("anchor", entry.anchor());
            rows.add(row);
        }
        return JSON.writeValueAsString(rows);
    }

    public static List<OutlineEntry> parseOutline(String json) {
        List<OutlineEntry> outline = new ArrayList<>();
        for (JsonNode node : JSON.readTree(json)) {
            outline.add(new OutlineEntry(
                    node.path("level").asInt(), node.path("text").asString(), node.path("anchor").asString()));
        }
        return outline;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

}
