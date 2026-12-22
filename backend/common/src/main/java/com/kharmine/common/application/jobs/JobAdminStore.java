package com.kharmine.common.application.jobs;

import com.kharmine.common.application.admin.AdminQueries.Page;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 실행 기록 화면과 재시작·중지·취소 (admin SPEC A6, DB 9.1). 요청 → 대상(task) → 시도(attempt, SPRING_BATCH면
 * JobExecution ID)를 이어서 보여 준다. 구현은 persistence 패키지.
 */
public interface JobAdminStore {

    record RequestFilter(
            JobType type, JobStatus status, TriggerSource trigger, Instant from, Instant to, boolean includePriceRefresh) {
    }

    record RequestRow(
            UUID id,
            JobType type,
            JobStatus status,
            TriggerSource trigger,
            ExecutionMode mode,
            String actorType,
            UUID actorUserId,
            String actorNickname,
            String reason,
            boolean dryRun,
            Instant createdAt,
            Instant updatedAt,
            int taskCount,
            int finishedTaskCount,
            int targetCount,
            int successCount,
            int failedCount,
            int skippedCount,
            int restartCount,
            UUID sourceRequestId) {
    }

    /** 건수는 시도가 끝났을 때만 있다(진행 중이면 null). */
    record AttemptRow(
            int attemptNo, Long batchJobExecutionId, Integer target, Integer success, Integer failed, Integer skipped,
            String errorCode, Instant startedAt, Instant endedAt) {
    }

    record TaskRow(UUID id, String targetType, UUID targetId, String targetKey, JobStatus status,
            List<AttemptRow> attempts) {
    }

    record OperationRow(String operation, String actorNickname, String reason, Instant createdAt) {
    }

    record RequestDetail(RequestRow request, String frozenParametersJson, List<TaskRow> tasks,
            List<OperationRow> operations) {
    }

    /** 이 워커가 실행 중인 대상 가운데 요청이 중지 요청 상태인 것. */
    record StopTarget(UUID taskId, Long batchJobExecutionId) {
    }

    Page<RequestRow> requests(RequestFilter filter, int page, int size);

    Optional<RequestDetail> request(UUID requestId);

    /** 요청 행을 잠그고 상태·실행 방식을 돌려준다. */
    Optional<RequestRow> lockRequest(UUID requestId);

    /** 같은 유형의 요청이 대기·실행·중지 요청 중인지(JOB_ALREADY_RUNNING 판정). */
    boolean hasActiveRequest(JobType type);

    /**
     * 실패·중단·복구 필요 대상만 다시 대기열에 넣는다. 성공·부분 실패 대상은 그대로 둔다(AT-44). 요청은 QUEUED로 돌린다.
     *
     * @return 다시 넣은 대상 수
     */
    int requeueFailedTasks(UUID requestId, Instant now);

    /** 요청을 STOP_REQUESTED로 두고, 아직 시작하지 않은 대상은 바로 STOPPED로 한다. 실행 중인 대상이 없으면 요청도 STOPPED. */
    void requestStop(UUID requestId, Instant now);

    /** 시작 전 요청을 취소한다(대상 모두 CANCELLED). */
    void cancel(UUID requestId, Instant now);

    /** 시작한 대상(시도 기록)이 하나라도 있는지. */
    boolean hasStartedTasks(UUID requestId);

    void insertOperation(UUID id, UUID requestId, String operation, UUID actorUserId, String reason, Instant now);

    List<StopTarget> stopTargets(String workerId);

    /** 오늘(UTC 기준 {@code since} 이후) 끝난 요청 가운데 실패·부분 실패·복구 필요 수(현황 카드). */
    int countProblemRequestsSince(Instant since);

    int countActiveRequests();

    // --- 수동 실행 대상 확인(ID만 다룬다. 금액·수량은 읽지 않는다) ---

    /** 있는 종목만. */
    java.util.Set<UUID> existingInstrumentIds(java.util.Set<UUID> instrumentIds);

    /** 그 종목들의 KRW가 아닌 통화(환율도 함께 받기 위해). */
    java.util.Set<String> foreignCurrenciesOf(java.util.Set<UUID> instrumentIds);

    /** 있는 포트폴리오만(보관 포함). */
    java.util.Set<UUID> existingPortfolioIds(java.util.Set<UUID> portfolioIds);

    /** 있는 사용자만. */
    java.util.Set<UUID> existingUserIds(java.util.Set<UUID> userIds);
}
