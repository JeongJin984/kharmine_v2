package com.kharmine.common.application.portfolio;

import com.kharmine.common.domain.ledger.AssetAccountKind;
import com.kharmine.common.domain.ledger.SlotKind;
import com.kharmine.common.domain.portfolio.PlanTargets.Target;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 포트폴리오·배정·계획·점검 저장소. 구현은 persistence 패키지.
 * 사용자 자원을 찾는 메서드는 모두 소유자 조건을 쿼리에 포함한다(ARCH 10장).
 */
public interface PortfolioStore {

    enum PortfolioStatus {
        DRAFT,
        ACTIVE,
        ARCHIVED
    }

    /** @param heldRealAssets 실물 계좌의 자산이 담긴 적이 있으면 참. 다시 거짓이 되지 않는다 (INV-23) */
    record PortfolioRow(
            UUID id,
            UUID ownerUserId,
            String name,
            String description,
            PortfolioStatus status,
            UUID currentPlanVersionId,
            UUID currentSnapshotId,
            long stateGeneration,
            boolean heldRealAssets,
            int version,
            Instant createdAt) {
    }

    /** 배정 대상 슬롯과 그 계좌의 상태·구분. */
    record SlotRow(
            UUID id, UUID accountId, boolean accountActive, AssetAccountKind accountKind, SlotKind kind, UUID instrumentId, String currency) {
    }

    /**
     * @param quantity 배정한 수량·금액. null이면 전량(보유를 그대로 따라간다)
     * @param averageCost 이 포트폴리오에 담은 평균 단가. 현금이거나 모르면 null
     */
    record AllocationRow(
            UUID id, UUID portfolioId, UUID assetSlotId, BigDecimal quantity, BigDecimal averageCost, Instant validFrom, Instant validTo,
            int version) {
    }

    record DraftRow(
            UUID portfolioId,
            UUID basePlanVersionId,
            String targetsJson,
            String reportTitle,
            String reportSummary,
            String thesisMarkdown,
            String changeReason,
            BigDecimal defaultTolerancePp,
            boolean aiWritten,
            int version,
            Instant updatedAt) {
    }

    /** 발행된 계획 버전. 본문은 여기 없고 {@code bodyObjectKey}의 파일에 있다. */
    record PlanVersionRow(
            UUID id,
            UUID portfolioId,
            int versionNo,
            Instant effectiveFrom,
            BigDecimal defaultTolerancePp,
            String reportTitle,
            String reportSummary,
            String bodyObjectKey,
            String bodySha256,
            int bodyChars,
            String outlineJson,
            int readingMinutes,
            String changeReason,
            UUID createdBy) {
    }

    record ReviewRow(
            UUID id,
            UUID portfolioId,
            UUID planVersionId,
            int planVersionNo,
            Instant reviewedAt,
            String decision,
            String supportingMarkdown,
            String opposingMarkdown,
            Instant nextCheckAt,
            UUID correctionOfReviewId) {
    }

    // --- 포트폴리오 ---

    int countNotArchived(UUID ownerUserId);

    /** 추가 리포트 행을 잠근다. 포트폴리오를 먼저 잠근 뒤에 부른다. */
    void lockReportsOf(UUID portfolioId);

    /** 발행된 투자 논리와 추가 리포트의 본문 파일 키. */
    List<String> bodyObjectKeysOf(UUID portfolioId);

    /** 포트폴리오와 딸린 행을 모두 지운다. 원장은 그대로다. 포트폴리오와 리포트를 잠근 뒤에 부른다. */
    void deletePortfolio(UUID portfolioId);

    void insertPortfolio(PortfolioRow portfolio);

    Optional<PortfolioRow> findPortfolio(UUID portfolioId, UUID ownerUserId);

    /** SELECT … FOR UPDATE. 포트폴리오를 바꾸는 트랜잭션은 이 행을 먼저 잠근다. */
    Optional<PortfolioRow> lockPortfolio(UUID portfolioId, UUID ownerUserId);

    /** 소유자 확인 없이 잠근다. worker의 재계산처럼 사용자 요청이 아닌 경로에서만 쓴다. */
    Optional<PortfolioRow> lockPortfolioById(UUID portfolioId);

    /** 소유자가 탈퇴를 마쳤는지. 포트폴리오 행을 잠근 뒤에 읽어야 삭제 작업과 순서가 정해진다. */
    boolean ownerWithdrawn(UUID ownerUserId);

    List<PortfolioRow> listPortfolios(UUID ownerUserId);

    boolean updatePortfolio(
            UUID portfolioId, String name, String description, PortfolioStatus status, int expectedVersion, Instant now);

    /** 평가 입력(배정·계획·배정된 슬롯의 원장)이 바뀌었음을 표시한다. */
    void bumpStateGeneration(UUID portfolioId);

    void setCurrentPlan(UUID portfolioId, UUID planVersionId, Instant now);

    // --- 배정 ---

    /** 슬롯 행을 잠그고 읽는다(소유자 조건 포함). 여러 슬롯은 ID 순서로 잠근다. */
    Optional<SlotRow> lockSlot(UUID assetSlotId, UUID ownerUserId);

    /** 잠그지 않고 읽는다(소유자 조건 포함). */
    Optional<SlotRow> findSlot(UUID assetSlotId, UUID ownerUserId);

    /** 여러 슬롯을 한 번에 읽는다(소유자 조건 포함, 순서 없음). */
    List<SlotRow> findSlots(Collection<UUID> assetSlotIds, UUID ownerUserId);

    /** 잠금 읽기(FOR UPDATE): 변경 트랜잭션에서 지금 커밋된 배정을 본다. */
    List<AllocationRow> activeAllocationsOfSlot(UUID assetSlotId);

    /** 잠금 읽기: 이 포트폴리오에 지금 배정된 자산의 계좌 구분. 배정이 없으면 비어 있다. */
    Set<AssetAccountKind> lockAccountKinds(UUID portfolioId);

    /** 화면 표시용 계좌 구분. 보관돼 배정이 모두 끝난 포트폴리오는 마지막 배정으로 알려 준다. */
    Set<AssetAccountKind> accountKinds(UUID portfolioId);

    /** 잠그지 않고 읽는 보유 수량. 없으면 0. */
    BigDecimal holdingQuantity(UUID assetSlotId);

    /** 잠금 읽기: 지금 커밋된 보유 수량. 없으면 0. */
    BigDecimal lockHoldingQuantity(UUID assetSlotId);

    /** 지금 자산의 평균 단가. 현금이거나 모르면 비어 있다. */
    Optional<BigDecimal> holdingAverageCost(UUID assetSlotId);

    /**
     * @param quantity null이면 전량
     * @param averageCost 이 포트폴리오에 담은 평균 단가. 모르면 null
     */
    void insertAllocation(
            UUID id, UUID ownerUserId, UUID portfolioId, UUID assetSlotId, BigDecimal quantity,
            BigDecimal averageCost, Instant now);

    /** 담은 단가만 고친다. 배정 자체는 그대로라 버전은 바뀌지 않는다. */
    void updateAllocationCost(UUID allocationId, BigDecimal averageCost);

    /** 버전이 맞고 아직 활성일 때만 끝낸다. */
    boolean endAllocation(UUID allocationId, int expectedVersion, Instant now);

    Optional<AllocationRow> findAllocation(UUID allocationId, UUID ownerUserId);

    List<AllocationRow> allocations(UUID portfolioId, boolean activeOnly);

    /** 그 포트폴리오의 활성 배정을 모두 끝낸다(보관). 끝낸 수를 돌려준다. */
    int endAllocationsOfPortfolio(UUID portfolioId, Instant now);

    /** 그 계좌 슬롯의 활성 배정을 모두 끝낸다(계좌 보관·삭제). 영향받은 포트폴리오 ID를 돌려준다. */
    Set<UUID> endAllocationsOfAccount(UUID accountId, Instant now);

    /** 그 슬롯들이 활성 배정된 포트폴리오. */
    Set<UUID> portfoliosHoldingSlots(Collection<UUID> assetSlotIds);

    /** 그 사용자의 보관되지 않은 포트폴리오(시세 갱신 뒤 재계산 대상). */
    Set<UUID> activePortfolioIdsOf(UUID ownerUserId);

    /** 그 종목이나 그 통화의 자산이 배정돼 있는 보관되지 않은 포트폴리오(시세 갱신 뒤 재계산 대상). */
    Set<UUID> portfoliosAffectedBy(Collection<UUID> instrumentIds, Collection<String> currencies);

    /** 그 사용자의 활성 배정(슬롯별). 자산 화면의 배정 여부 표시에 쓴다. */
    record SlotAllocation(
            UUID assetSlotId, UUID allocationId, UUID portfolioId, String portfolioName, BigDecimal quantity) {
    }

    List<SlotAllocation> activeAllocationsOfOwner(UUID ownerUserId);

    /** 이 계좌의 자산이 {@code heldRealAssets}인 포트폴리오에 담긴 적이 있는지. 끝난 배정도 센다 (INV-23). */
    boolean accountSharedRealPortfolio(UUID accountId);

    /** 계좌를 지울 때 그 계좌 슬롯의 배정 이력까지 지운다(슬롯 행이 사라지므로 남길 수 없다). */
    void deleteAllocationsOfAccount(UUID accountId);

    /**
     * 현재 계획의 목표에 있는 종목(보유하지 않아도 시세를 받는다). 사용자 정보는 결과에 없다.
     *
     * @param ownerUserId null이면 전 사용자
     * @param portfolioId null이면 그 사용자의 모든 포트폴리오
     */
    Set<UUID> targetInstrumentIds(UUID ownerUserId, UUID portfolioId);

    // --- 계획 ---

    Optional<DraftRow> findDraft(UUID portfolioId);

    /** SELECT … FOR UPDATE. 앞서 읽은 화면이 아니라 지금 커밋된 초안을 본다. */
    Optional<DraftRow> lockDraft(UUID portfolioId);

    void insertDraft(DraftRow draft);

    /** 버전이 맞을 때만 바꾸고 버전을 올린다. */
    boolean updateDraft(DraftRow draft, int expectedVersion);

    int nextPlanVersionNo(UUID portfolioId);

    void insertPlanVersion(PlanVersionRow plan, List<Target> targets);

    List<PlanVersionRow> listPlanVersions(UUID portfolioId);

    Optional<PlanVersionRow> findPlanVersion(UUID portfolioId, int versionNo);

    Optional<PlanVersionRow> findPlanVersionById(UUID planVersionId);

    List<Target> targetsOf(UUID planVersionId);

    /** 그 시각에 적용 중이던 계획(effective_from ≤ at 중 가장 최근). */
    Optional<PlanVersionRow> planEffectiveAt(UUID portfolioId, Instant at);

    // --- 점검 ---

    void insertReview(ReviewRow review, UUID createdBy);

    List<ReviewRow> listReviews(UUID portfolioId);

    Optional<ReviewRow> findReview(UUID reviewId, UUID portfolioId);
}
