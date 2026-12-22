package com.kharmine.common.application.portfolio;

import com.kharmine.common.application.jobs.JobQueue;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.support.Ids;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 포트폴리오 재계산 요청 (SPEC 9장 재계산 시점). 평가 입력을 바꾸는 트랜잭션이 <b>같은 트랜잭션에서</b> 요청을 저장한다
 * (메모리 이벤트에 기대지 않는다, ARCH 12.4). worker가 가져가 스냅샷을 만든다.
 */
@Component
public class RecalculationRequests {

    public static final String TARGET_TYPE = "PORTFOLIO";
    private static final java.util.regex.Pattern UUID_TEXT =
            java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final JobQueue queue;
    private final PortfolioStore portfolios;
    private final Ids ids;
    private final Clock clock;

    public RecalculationRequests(JobQueue queue, PortfolioStore portfolios, Ids ids, Clock clock) {
        this.queue = queue;
        this.portfolios = portfolios;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * @param ownerUserId 그 요청을 볼 수 있는 사용자(포트폴리오 소유자). 시세 갱신 뒤처럼 주인을 따지지 않으면 null
     * @return 요청 ID
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID forPortfolio(UUID portfolioId, UUID ownerUserId) {
        UUID requestId = ids.next();
        String parameters = "{\"portfolioId\":\"" + portfolioId + "\"}";
        queue.enqueue(
                new NewRequest(
                        requestId, JobType.PORTFOLIO_RECALCULATE, TriggerSource.SYSTEM, ExecutionMode.LIGHTWEIGHT,
                        null, ownerUserId, JobQueue.PRIORITY_INTERACTIVE, parameters, null, false),
                List.of(new NewTask(ids.next(), TARGET_TYPE, portfolioId.toString(), parameters)),
                clock.instant());
        return requestId;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void forPortfolios(Collection<UUID> portfolioIds, UUID ownerUserId) {
        // 순서를 고정해 같은 묶음을 여러 트랜잭션이 넣어도 잠금 순서가 같게 한다.
        for (UUID portfolioId : new TreeSet<>(portfolioIds)) {
            forPortfolio(portfolioId, ownerUserId);
        }
    }

    /** 거래가 바꾼 슬롯이 배정된 포트폴리오. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void forSlots(Collection<UUID> assetSlotIds, UUID ownerUserId) {
        forPortfolios(portfolios.portfoliosHoldingSlots(assetSlotIds), ownerUserId);
    }

    /** 시세·환율을 받은 종목·통화의 자산이 배정된 포트폴리오(전 사용자). */
    @Transactional
    public int afterPriceUpdate(Collection<UUID> instrumentIds, Collection<String> currencies) {
        Set<UUID> affected = portfolios.portfoliosAffectedBy(instrumentIds, currencies);
        forPortfolios(affected, null);
        return affected.size();
    }

    public static UUID portfolioIdOf(String fixedParametersJson) {
        // 우리가 만든 고정 형식이다: {"portfolioId":"<uuid>"} (DB가 공백을 넣어 돌려줄 수 있다)
        java.util.regex.Matcher matcher = UUID_TEXT.matcher(fixedParametersJson);
        if (!matcher.find()) {
            throw new IllegalArgumentException("portfolioId is missing");
        }
        return UUID.fromString(matcher.group());
    }
}
