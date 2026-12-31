package com.kharmine.common.application.jobs;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * DB 작업 큐 (DB 9.1, ARCH 12장). api·admin은 요청을 저장만 하고, worker가 대상(task)을 claim해 처리한다.
 * 큐 요청과 업무 변경은 같은 트랜잭션에 저장한다(메모리 이벤트에 기대지 않는다).
 */
public interface JobQueue {

    enum JobType {
        PRICE_REFRESH,
        PRICE_SYNC,
        INSTRUMENT_SYNC,
        PORTFOLIO_RECALCULATE,
        BADGE_REBUILD,
        REPORT_STORAGE_GC,
        ACCOUNT_DELETION,
        HOUSEKEEPING,
        DAILY_CLOSE_SYNC
    }

    enum TriggerSource {
        SCHEDULE,
        PAGE_OPEN,
        BUTTON,
        ADMIN,
        SYSTEM
    }

    enum ExecutionMode {
        /** 재시작·단계 기록이 필요한 작업. task 하나 = JobInstance 하나. */
        SPRING_BATCH,
        /** 화면에서 생기는 가벼운 작업. Spring Batch를 거치지 않는다. */
        LIGHTWEIGHT
    }

    enum JobStatus {
        QUEUED,
        RUNNING,
        SUCCEEDED,
        PARTIAL_FAILED,
        FAILED,
        STOP_REQUESTED,
        STOPPED,
        CANCELLED,
        RECOVERY_REQUIRED
    }

    /** 화면 요청이 매일 전체 갱신보다 먼저 처리되도록 숫자가 작을수록 먼저다 (ARCH 8장). */
    int PRIORITY_INTERACTIVE = 10;
    int PRIORITY_BACKGROUND = 100;

    /** {@code actorUserId}가 null이면 SYSTEM. {@code ownerUserId}는 그 요청을 조회할 수 있는 사용자. */
    record NewRequest(
            UUID id,
            JobType type,
            TriggerSource trigger,
            ExecutionMode mode,
            UUID actorUserId,
            UUID ownerUserId,
            int priority,
            String frozenParametersJson,
            String reason,
            boolean dryRun) {
    }

    record NewTask(UUID id, String targetType, String targetKey, String fixedParametersJson) {
    }

    record ClaimedTask(
            UUID taskId,
            UUID requestId,
            JobType type,
            ExecutionMode mode,
            boolean dryRun,
            String fixedParametersJson,
            int attemptNo) {
    }

    /** 요청 상태와, 그 요청의 대상들이 남긴 마지막 시도 건수의 합. */
    record RequestView(
            UUID id,
            JobType type,
            JobStatus status,
            TriggerSource trigger,
            boolean dryRun,
            Instant createdAt,
            Instant updatedAt,
            int targetCount,
            int successCount,
            int failedCount,
            int skippedCount) {
    }

    void enqueue(NewRequest request, List<NewTask> tasks, Instant now);

    /**
     * 다음 대상을 가져온다(SELECT … FOR UPDATE SKIP LOCKED, 짧은 트랜잭션). 임대가 끝난 RUNNING 대상도 다시 가져온다
     * (워커가 죽은 경우). 시도 횟수가 {@code maxAttempts}를 넘은 대상은 가져오지 않고 RECOVERY_REQUIRED로 둔다.
     */
    Optional<ClaimedTask> claimNext(
            String workerId, Instant now, Duration lease, Set<ExecutionMode> modes, int maxAttempts);

    /** 요청을 만들되 바로 CANCELLED로 둔다(스케줄 회차에 대상이 없을 때). */
    void enqueueCancelled(NewRequest request, String reasonCode, Instant now);

    /** 가져간 대상을 처리하지 않고 큐로 돌려놓는다(업무 잠금을 얻지 못했을 때). 시도 기록은 남기지 않는다. */
    void release(UUID taskId, String workerId, int attemptNo, Instant now);

    /** 그 요청에 아직 끝나지 않은 대상이 있는지. */
    boolean hasUnfinishedTasks(UUID requestId);

    /** 임대를 연장한다. 이미 다른 워커가 가져갔으면 false(임대 상실 → 결과를 반영하면 안 된다). */
    boolean heartbeat(UUID taskId, String workerId, Instant now, Duration lease);

    void attachBatchExecution(UUID taskId, int attemptNo, long batchJobExecutionId);

    /**
     * 시도를 끝내고 대상·요청 상태를 갱신한다. 임대를 잃었으면 아무것도 바꾸지 않고 false.
     *
     * @param countsJson {@code {"target":n,"success":n,"failed":n,"skipped":n}}
     */
    boolean complete(
            UUID taskId, String workerId, int attemptNo, JobStatus taskStatus, String countsJson, String errorCode,
            Instant now);

    /** {@code ownerUserId}가 null이 아니면 그 사용자에게 귀속된 요청만 찾는다. */
    Optional<RequestView> findRequest(UUID requestId, UUID ownerUserId);

    /**
     * 같은 사용자의 최근 요청(화면 열기 합치기, 버튼 간격 판정).
     *
     * @param coveringJson null이 아니면 이 파라미터를 모두 담고 있는 요청만 찾는다(범위가 같고 종목·통화가 빠짐없는 요청)
     */
    Optional<RequestView> latestRequest(
            UUID actorUserId, JobType type, TriggerSource trigger, String coveringJson, Instant since);
}
