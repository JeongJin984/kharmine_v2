package com.kharmine.common.application.jobs;

import com.kharmine.common.application.admin.AdminQueries.Page;
import com.kharmine.common.application.admin.OperatorGuard;
import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.jobs.JobAdminStore.RequestDetail;
import com.kharmine.common.application.jobs.JobAdminStore.RequestFilter;
import com.kharmine.common.application.jobs.JobAdminStore.RequestRow;
import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobStatus;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 배치 수동 실행·재시작·중지·취소 (admin SPEC A6, WEB 2.6). 모두 {@code batch:run} + 사유이고 감사 로그를 남긴다.
 * 수동 실행은 화면에서 재인증도 확인한다. 요청은 SPRING_BATCH로 저장만 하고 실행은 worker가 한다(admin은 Job을 돌리지
 * 않는다).
 */
@Service
public class JobAdminService {

    public static final Set<JobType> MANUAL_TYPES =
            Set.of(JobType.PRICE_SYNC, JobType.INSTRUMENT_SYNC, JobType.PORTFOLIO_RECALCULATE, JobType.BADGE_REBUILD,
                    JobType.DAILY_CLOSE_SYNC);
    public static final int MAX_TARGETS = 500;
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    public static final int PAGE_SIZE = 20;

    /** 재계산 기준: 지금 입력으로 새 평가, 또는 지정 시각의 저장된 입력으로 다시 계산(과거 평가). */
    public enum RecalculationBasis {
        CURRENT,
        AT
    }

    /**
     * 수동 실행 내용. {@code targetIds}는 시세(종목 ID, {@code allInstruments}가 false일 때)·재계산(포트폴리오 ID)·
     * 라벨(사용자 ID)의 대상이다. 작업 유형에 맞지 않는 항목은 무시하지 않고 입력 오류로 돌려준다.
     */
    public record ManualRun(
            JobType type, boolean allInstruments, List<UUID> targetIds, RecalculationBasis basis, Instant at,
            boolean dryRun) {
    }

    /** 수동 실행 폼의 대상 미리보기(건수만). */
    public record Preview(int heldInstruments, int foreignCurrencies) {
    }

    private final JobQueue queue;
    private final JobAdminStore store;
    private final MarketDataStore marketData;
    private final OperatorGuard guard;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public JobAdminService(
            JobQueue queue, JobAdminStore store, MarketDataStore marketData, OperatorGuard guard, AuditLog audit, Ids ids,
            Clock clock) {
        this.queue = queue;
        this.store = store;
        this.marketData = marketData;
        this.guard = guard;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    // --- 조회 ---

    @Transactional(readOnly = true)
    public Page<RequestRow> requests(RequestFilter filter, int page) {
        return store.requests(filter, page, PAGE_SIZE);
    }

    @Transactional(readOnly = true)
    public Optional<RequestDetail> request(UUID requestId) {
        return store.request(requestId);
    }

    @Transactional(readOnly = true)
    public Preview preview() {
        return new Preview(marketData.allHeldInstrumentIds().size(), marketData.allHeldForeignCurrencies().size());
    }

    @Transactional(readOnly = true)
    public int problemRequestsSince(Instant since) {
        return store.countProblemRequestsSince(since);
    }

    @Transactional(readOnly = true)
    public int activeRequests() {
        return store.countActiveRequests();
    }

    // --- 수동 실행 ---

    @Transactional
    public UUID requestManual(UUID actorId, ManualRun run, String reason, String requestId) {
        guard.require(actorId, Permissions.BATCH_RUN);
        String why = OperatorGuard.reason(reason);
        if (run.type() == null || !MANUAL_TYPES.contains(run.type())) {
            throw invalid("수동으로 실행할 수 없는 작업 유형입니다.", "type");
        }
        List<UUID> targets = run.targetIds() == null ? List.of() : run.targetIds();
        if (targets.size() > MAX_TARGETS) {
            throw invalid("대상은 " + MAX_TARGETS + "개까지 지정할 수 있습니다.", "targets");
        }
        UUID id = ids.next();
        List<NewTask> tasks = new ArrayList<>();
        Map<String, Object> frozen = new LinkedHashMap<>();
        frozen.put("trigger", "ADMIN");
        frozen.put("maxAttempts", DEFAULT_MAX_ATTEMPTS);

        switch (run.type()) {
            case PRICE_SYNC -> {
                requireNotRunning(JobType.PRICE_SYNC);
                List<UUID> instruments;
                Set<String> currencies;
                if (run.allInstruments()) {
                    if (!targets.isEmpty()) {
                        throw invalid("전체 갱신에는 종목을 지정하지 않습니다.", "targets");
                    }
                    instruments = new ArrayList<>(new TreeSet<>(marketData.allHeldInstrumentIds()));
                    currencies = new TreeSet<>(marketData.allHeldForeignCurrencies());
                } else {
                    Set<UUID> wanted = new TreeSet<>(targets);
                    if (wanted.isEmpty()) {
                        throw invalid("갱신할 종목을 1개 이상 지정하거나 전체 갱신을 고르세요.", "targets");
                    }
                    Set<UUID> existing = store.existingInstrumentIds(wanted);
                    if (existing.size() != wanted.size()) {
                        throw invalid("없는 종목이 " + (wanted.size() - existing.size()) + "개 있습니다.", "targets");
                    }
                    instruments = new ArrayList<>(wanted);
                    currencies = store.foreignCurrenciesOf(wanted);
                }
                frozen.put("scope", run.allInstruments() ? "ALL" : "LISTED");
                frozen.put("instrumentCount", instruments.size());
                for (int from = 0; from < instruments.size() || (from == 0 && !currencies.isEmpty());
                        from += SchedulePlanner.INSTRUMENTS_PER_TASK) {
                    List<UUID> batch = instruments.subList(Math.min(from, instruments.size()),
                            Math.min(from + SchedulePlanner.INSTRUMENTS_PER_TASK, instruments.size()));
                    tasks.add(new NewTask(ids.next(), "INSTRUMENT_BATCH",
                            "batch-" + (from / SchedulePlanner.INSTRUMENTS_PER_TASK),
                            PriceTaskParameters.toJson("ADMIN", batch, from == 0 ? currencies : Set.of())));
                }
            }
            case INSTRUMENT_SYNC -> {
                requireNotRunning(JobType.INSTRUMENT_SYNC);
                if (!targets.isEmpty()) {
                    throw invalid("종목 마스터 갱신에는 대상을 지정하지 않습니다.", "targets");
                }
                tasks.add(new NewTask(ids.next(), "SYSTEM", JobType.INSTRUMENT_SYNC.name(), "{\"trigger\":\"ADMIN\"}"));
            }
            case DAILY_CLOSE_SYNC -> {
                requireNotRunning(JobType.DAILY_CLOSE_SYNC);
                if (!targets.isEmpty()) {
                    throw invalid("일별 종가 갱신에는 대상을 지정하지 않습니다.", "targets");
                }
                tasks.add(new NewTask(ids.next(), "SYSTEM", JobType.DAILY_CLOSE_SYNC.name(), "{\"trigger\":\"ADMIN\"}"));
            }
            case PORTFOLIO_RECALCULATE -> {
                Set<UUID> wanted = requireExisting(targets, store.existingPortfolioIds(new TreeSet<>(targets)), "포트폴리오");
                RecalculationBasis basis = run.basis() == null ? RecalculationBasis.CURRENT : run.basis();
                if (basis == RecalculationBasis.AT && (run.at() == null || run.at().isAfter(clock.instant()))) {
                    throw invalid("다시 계산할 기준 시각은 지금 이전이어야 합니다.", "at");
                }
                frozen.put("basis", basis.name());
                if (basis == RecalculationBasis.AT) {
                    frozen.put("at", run.at().toString());
                }
                for (UUID portfolioId : wanted) {
                    // portfolioId를 맨 앞에 둔다(RecalculationRequests.portfolioIdOf가 첫 UUID를 읽는다).
                    String parameters = "{\"portfolioId\":\"" + portfolioId + "\",\"basis\":\"" + basis.name() + "\""
                            + (basis == RecalculationBasis.AT ? ",\"at\":\"" + run.at() + "\"" : "") + "}";
                    tasks.add(new NewTask(ids.next(), "PORTFOLIO", portfolioId.toString(), parameters));
                }
            }
            case BADGE_REBUILD -> {
                Set<UUID> wanted = requireExisting(targets, store.existingUserIds(new TreeSet<>(targets)), "사용자");
                for (UUID userId : wanted) {
                    tasks.add(new NewTask(ids.next(), "USER", userId.toString(), "{\"userId\":\"" + userId + "\"}"));
                }
            }
            default -> throw invalid("수동으로 실행할 수 없는 작업 유형입니다.", "type");
        }
        if (tasks.isEmpty()) {
            throw new DomainException(ErrorCode.NO_ELIGIBLE_TARGETS, "실행할 대상이 없습니다.");
        }
        frozen.put("taskCount", tasks.size());
        String frozenJson = toJson(frozen);
        queue.enqueue(
                new NewRequest(id, run.type(), TriggerSource.ADMIN, ExecutionMode.SPRING_BATCH, actorId, null,
                        JobQueue.PRIORITY_BACKGROUND, frozenJson, why, run.dryRun()),
                tasks, clock.instant());
        audit.operatorSuccess(actorId, run.dryRun() ? "JOB_MANUAL_DRY_RUN" : "JOB_MANUAL_RUN", "JOB_REQUEST", id.toString(), why,
                requestId, null, Map.of("jobType", run.type().name(), "dryRun", run.dryRun(), "taskCount", tasks.size()));
        return id;
    }

    // --- 재시작·중지·취소 ---

    /** 실패·중단된 대상만 새 실행으로 다시 돌린다(AT-44). LIGHTWEIGHT 요청은 재시작하지 않고 새 요청을 만든다. */
    @Transactional
    public void restart(UUID actorId, UUID requestId, String reason, String auditRequestId) {
        guard.require(actorId, Permissions.BATCH_RUN);
        String why = OperatorGuard.reason(reason);
        RequestRow request = store.lockRequest(requestId).orElseThrow(OperatorGuard::notFound);
        if (request.mode() != ExecutionMode.SPRING_BATCH) {
            throw invalidState("화면 갱신 같은 가벼운 작업은 재시작하지 않습니다. 새로 요청해 주세요.");
        }
        if (!Set.of(JobStatus.FAILED, JobStatus.PARTIAL_FAILED, JobStatus.STOPPED, JobStatus.RECOVERY_REQUIRED)
                .contains(request.status())) {
            throw invalidState("실패·부분 실패·중지·복구 필요 상태인 작업만 재시작할 수 있습니다.");
        }
        Instant now = clock.instant();
        // 작업 기록을 먼저 남긴다. 시도 한도는 이 시각 이후의 시도만 센다.
        store.insertOperation(ids.next(), requestId, "RESTART", actorId, why, now);
        int requeued = store.requeueFailedTasks(requestId, now);
        if (requeued == 0) {
            throw invalidState("다시 실행할 실패·중단 대상이 없습니다. 일부 종목만 실패했다면 그 종목으로 새 수동 갱신을 요청하세요.");
        }
        audit.operatorSuccess(actorId, "JOB_RESTART", "JOB_REQUEST", requestId.toString(), why, auditRequestId,
                Map.of("status", request.status().name()), Map.of("status", "QUEUED", "requeuedTasks", requeued));
    }

    /** 실행 중인 작업을 협력적으로 멈춘다. 이미 반영된 결과는 되돌리지 않는다. */
    @Transactional
    public void stop(UUID actorId, UUID requestId, String reason, String auditRequestId) {
        guard.require(actorId, Permissions.BATCH_RUN);
        String why = OperatorGuard.reason(reason);
        RequestRow request = store.lockRequest(requestId).orElseThrow(OperatorGuard::notFound);
        if (request.mode() != ExecutionMode.SPRING_BATCH
                || !(request.status() == JobStatus.RUNNING || request.status() == JobStatus.QUEUED)) {
            throw invalidState("대기·실행 중인 배치 작업만 중지할 수 있습니다.");
        }
        Instant now = clock.instant();
        store.insertOperation(ids.next(), requestId, "STOP", actorId, why, now);
        store.requestStop(requestId, now);
        audit.operatorSuccess(actorId, "JOB_STOP", "JOB_REQUEST", requestId.toString(), why, auditRequestId,
                Map.of("status", request.status().name()), Map.of("status", "STOP_REQUESTED"));
    }

    /** 시작 전 요청만 취소한다. 하나라도 시작했으면 중지를 써야 한다. */
    @Transactional
    public void cancel(UUID actorId, UUID requestId, String reason, String auditRequestId) {
        guard.require(actorId, Permissions.BATCH_RUN);
        String why = OperatorGuard.reason(reason);
        RequestRow request = store.lockRequest(requestId).orElseThrow(OperatorGuard::notFound);
        if (request.status() != JobStatus.QUEUED || store.hasStartedTasks(requestId)) {
            throw invalidState("시작 전인 작업만 취소할 수 있습니다. 실행 중이면 중지를 쓰세요.");
        }
        Instant now = clock.instant();
        store.insertOperation(ids.next(), requestId, "CANCEL", actorId, why, now);
        store.cancel(requestId, now);
        audit.operatorSuccess(actorId, "JOB_CANCEL", "JOB_REQUEST", requestId.toString(), why, auditRequestId,
                Map.of("status", request.status().name()), Map.of("status", "CANCELLED"));
    }

    // --- 규칙 ---

    private void requireNotRunning(JobType type) {
        if (store.hasActiveRequest(type)) {
            throw new DomainException(ErrorCode.JOB_ALREADY_RUNNING, "같은 작업이 이미 대기 중이거나 실행 중입니다.");
        }
    }

    private static Set<UUID> requireExisting(List<UUID> targets, Set<UUID> existing, String label) {
        Set<UUID> wanted = new TreeSet<>(targets);
        if (wanted.isEmpty()) {
            throw invalid("대상 " + label + " ID를 1개 이상 입력해 주세요.", "targets");
        }
        if (existing.size() != wanted.size()) {
            throw invalid("없는 " + label + "가 " + (wanted.size() - existing.size()) + "개 있습니다.", "targets");
        }
        return wanted;
    }

    private static String toJson(Map<String, Object> value) {
        StringBuilder json = new StringBuilder("{");
        value.forEach((key, item) -> {
            if (json.length() > 1) {
                json.append(',');
            }
            json.append('"').append(key).append("\":");
            json.append(item instanceof Number || item instanceof Boolean ? item.toString() : "\"" + item + "\"");
        });
        return json.append('}').toString();
    }

    private static DomainException invalid(String message, String field) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    private static DomainException invalidState(String message) {
        return new DomainException(ErrorCode.INVALID_JOB_STATE, message);
    }
}
