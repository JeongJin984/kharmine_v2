package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.portfolio.PortfolioService.ItemLabel;
import com.kharmine.common.application.portfolio.PortfolioStore.PlanVersionRow;
import com.kharmine.common.application.portfolio.PortfolioStore.PortfolioRow;
import com.kharmine.common.application.portfolio.PortfolioStore.ReviewRow;
import com.kharmine.common.application.portfolio.SnapshotStore.InputReference;
import com.kharmine.common.application.portfolio.SnapshotStore.SnapshotRow;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import com.kharmine.common.domain.portfolio.PortfolioValuation.Item;
import com.kharmine.common.domain.portfolio.TargetKey;
import com.kharmine.common.domain.report.ReportRules;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 평가 이력 조회와 점검 기록 (SPEC 8장 점검 기록, 9장). 점검 기록은 작성 후 고칠 수 없다. */
@Service
public class PortfolioHistoryService {

    private static final int MAX_SNAPSHOTS = 200;
    private static final int MAX_EVIDENCE_CHARS = 10_000;
    private static final Set<String> DECISIONS = Set.of("KEEP", "REVISE", "ABANDON");

    public record ReviewInput(
            Integer planVersionNumber,
            String decision,
            String supportingEvidenceMarkdown,
            String opposingEvidenceMarkdown,
            Instant nextCheckAt,
            UUID correctionOfReviewId) {
    }

    /** {@code items}의 허용폭은 그 스냅샷의 계획 버전에서 읽어 채운다. */
    public record SnapshotDetail(
            SnapshotRow snapshot, List<Item> items, Map<TargetKey, ItemLabel> labels, Map<String, Integer> inputCounts) {
    }

    private final PortfolioStore store;
    private final SnapshotStore snapshots;
    private final PortfolioService portfolios;
    private final Ids ids;
    private final Clock clock;

    public PortfolioHistoryService(
            PortfolioStore store, SnapshotStore snapshots, PortfolioService portfolios, Ids ids, Clock clock) {
        this.store = store;
        this.snapshots = snapshots;
        this.portfolios = portfolios;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 평가 이력 ---

    @Transactional(readOnly = true)
    public List<SnapshotRow> snapshots(UUID ownerUserId, UUID portfolioId) {
        portfolios.row(ownerUserId, portfolioId);
        return snapshots.listSnapshots(portfolioId, MAX_SNAPSHOTS);
    }

    @Transactional(readOnly = true)
    public SnapshotDetail snapshot(UUID ownerUserId, UUID portfolioId, UUID snapshotId) {
        portfolios.row(ownerUserId, portfolioId);
        SnapshotRow snapshot =
                snapshots.findSnapshot(snapshotId, portfolioId).orElseThrow(PortfolioService::notFound);

        // 허용폭은 스냅샷에 따로 두지 않는다. 그 스냅샷이 쓴 (불변) 계획 버전의 값이다.
        Map<TargetKey, BigDecimal> tolerances = new HashMap<>();
        BigDecimal defaultTolerance = null;
        if (snapshot.planVersionId() != null) {
            PlanVersionRow plan = store.findPlanVersionById(snapshot.planVersionId()).orElseThrow();
            defaultTolerance = plan.defaultTolerancePp();
            for (Target target : store.targetsOf(plan.id())) {
                tolerances.put(target.key(), target.tolerancePp());
            }
        }
        List<Item> items = new ArrayList<>();
        Map<TargetKey, ItemLabel> labels = new LinkedHashMap<>();
        for (Item item : snapshots.itemsOf(snapshotId)) {
            BigDecimal tolerance = tolerances.getOrDefault(item.key(), defaultTolerance);
            items.add(new Item(
                    item.key(), item.valueKrw(), item.targetWeightPct(), item.currentWeightPct(), item.driftPp(),
                    tolerance, item.state()));
            labels.put(item.key(), portfolios.label(item.key()));
        }
        // 입력 요약: 종류별 건수만 준다(내부 ID를 늘어놓지 않는다).
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (InputReference reference : snapshots.referencesOf(snapshotId)) {
            counts.merge(reference.type(), 1, Integer::sum);
        }
        return new SnapshotDetail(snapshot, items, labels, counts);
    }

    // --- 점검 기록 ---

    @Transactional
    public ReviewRow addReview(UUID ownerUserId, UUID portfolioId, ReviewInput input) {
        PortfolioRow portfolio = store.lockPortfolio(portfolioId, ownerUserId).orElseThrow(PortfolioService::notFound);
        PortfolioService.requireNotArchived(portfolio);
        if (input.decision() == null || !DECISIONS.contains(input.decision())) {
            throw PortfolioService.invalid("decision", "판단은 KEEP, REVISE, ABANDON 중 하나여야 합니다.");
        }
        PlanVersionRow plan;
        if (input.planVersionNumber() != null) {
            plan = store.findPlanVersion(portfolioId, input.planVersionNumber())
                    .orElseThrow(() -> PortfolioService.invalid("planVersionNumber", "없는 계획 버전입니다."));
        } else if (portfolio.currentPlanVersionId() != null) {
            plan = store.findPlanVersionById(portfolio.currentPlanVersionId()).orElseThrow();
        } else {
            throw PortfolioService.invalid("planVersionNumber", "발행된 계획이 있어야 점검 기록을 남길 수 있습니다.");
        }
        String supporting = evidence(input.supportingEvidenceMarkdown(), "supportingEvidenceMarkdown");
        String opposing = evidence(input.opposingEvidenceMarkdown(), "opposingEvidenceMarkdown");
        if (input.correctionOfReviewId() != null
                && store.findReview(input.correctionOfReviewId(), portfolioId).isEmpty()) {
            // 다른 포트폴리오(남의 것 포함)의 기록은 가리킬 수 없다.
            throw PortfolioService.invalid("correctionOfReviewId", "정정할 점검 기록을 찾을 수 없습니다.");
        }
        // ABANDON이어도 매도·보관 같은 다른 동작은 일으키지 않는다. 기록만 남긴다.
        ReviewRow review = new ReviewRow(
                ids.next(), portfolioId, plan.id(), plan.versionNo(), clock.instant(), input.decision(), supporting,
                opposing, input.nextCheckAt(), input.correctionOfReviewId());
        store.insertReview(review, ownerUserId);
        return review;
    }

    @Transactional(readOnly = true)
    public List<ReviewRow> reviews(UUID ownerUserId, UUID portfolioId) {
        portfolios.row(ownerUserId, portfolioId);
        return store.listReviews(portfolioId);
    }

    @Transactional(readOnly = true)
    public ReviewRow review(UUID ownerUserId, UUID portfolioId, UUID reviewId) {
        portfolios.row(ownerUserId, portfolioId);
        return store.findReview(reviewId, portfolioId).orElseThrow(PortfolioService::notFound);
    }

    private static String evidence(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (ReportRules.length(raw) > MAX_EVIDENCE_CHARS) {
            throw PortfolioService.invalid(field, "근거는 " + MAX_EVIDENCE_CHARS + "자까지 입력할 수 있습니다.");
        }
        return raw;
    }
}
