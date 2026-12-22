package com.kharmine.common.application.jobs;

import com.kharmine.common.application.jobs.JobQueue.ExecutionMode;
import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.JobQueue.NewRequest;
import com.kharmine.common.application.jobs.JobQueue.NewTask;
import com.kharmine.common.application.jobs.JobQueue.TriggerSource;
import com.kharmine.common.application.jobs.ScheduleStore.Schedule;
import com.kharmine.common.application.marketdata.MarketDataStore;
import com.kharmine.common.application.marketdata.PriceTaskParameters;
import com.kharmine.common.application.support.Ids;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 스케줄 회차를 작업 요청으로 등록한다 (ARCH 12.1). worker가 주기적으로 부른다.
 *
 * <ul>
 *   <li>하루 한 번, 스케줄의 시간대 기준 실행 시각(예: 23:59 Asia/Seoul = 14:59 UTC)마다 회차가 하나 생긴다.</li>
 *   <li>같은 회차는 (스케줄, 회차 시각) 고유 제약으로 한 번만 등록된다. 여러 번·동시에 불러도 요청은 하나다.</li>
 *   <li>서비스가 멈췄다 돌아오면 최근 48시간 안의 누락 회차만 보충한다.</li>
 *   <li>대상은 등록할 때 고정한다. 대상이 없으면 요청을 CANCELLED + NO_ELIGIBLE_TARGETS로 남긴다.</li>
 * </ul>
 */
public class SchedulePlanner {

    public static final Duration CATCH_UP_WINDOW = Duration.ofHours(48);
    public static final int INSTRUMENTS_PER_TASK = 50;

    private final ScheduleStore schedules;
    private final JobQueue queue;
    private final MarketDataStore marketData;
    private final Ids ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    public SchedulePlanner(
            ScheduleStore schedules, JobQueue queue, MarketDataStore marketData, Ids ids, Clock clock,
            TransactionTemplate tx) {
        this.schedules = schedules;
        this.queue = queue;
        this.marketData = marketData;
        this.ids = ids;
        this.clock = clock;
        this.tx = tx;
    }

    /** @return 새로 등록한 요청 ID */
    public List<UUID> planDue() {
        Instant now = clock.instant();
        List<UUID> created = new ArrayList<>();
        for (Schedule schedule : schedules.enabledSchedules()) {
            for (Instant firing : dueFirings(schedule, now)) {
                try {
                    UUID requestId = tx.execute(status -> register(schedule, firing, now));
                    if (requestId != null) {
                        created.add(requestId);
                    }
                } catch (DuplicateFiring e) {
                    // 다른 워커가 같은 회차를 먼저 등록했다. 이쪽 요청은 롤백됐다.
                }
            }
            schedules.markPlanned(schedule.id(), now);
        }
        return created;
    }

    /** 아직 등록하지 않았을 수 있는 회차: (마지막 확인 시각·활성화 시각·48시간 전 중 가장 늦은 때, 지금]. */
    static List<Instant> dueFirings(Schedule schedule, Instant now) {
        Instant from = now.minus(CATCH_UP_WINDOW);
        if (schedule.activatedAt().isAfter(from)) {
            from = schedule.activatedAt();
        }
        if (schedule.lastPlannedAt() != null && schedule.lastPlannedAt().isAfter(from)) {
            from = schedule.lastPlannedAt();
        }
        List<Instant> due = new ArrayList<>();
        LocalDate day = from.atZone(schedule.timezone()).toLocalDate();
        LocalDate lastDay = now.atZone(schedule.timezone()).toLocalDate();
        for (; !day.isAfter(lastDay); day = day.plusDays(1)) {
            Instant firing = ZonedDateTime.of(day, schedule.localRunTime(), schedule.timezone()).toInstant();
            if (firing.isAfter(from) && !firing.isAfter(now)) {
                due.add(firing);
            }
        }
        return due;
    }

    private UUID register(Schedule schedule, Instant firing, Instant now) {
        if (schedules.firingExists(schedule.id(), firing)) {
            return null;
        }
        UUID requestId = ids.next();
        List<NewTask> tasks = new ArrayList<>();
        String parameters;
        if (schedule.jobType() == JobType.PRICE_SYNC) {
            // 대상: 활성 계좌 보유 종목 전체(중복 제거)와 필요한 통화. 사용자 정보는 들어가지 않는다.
            List<UUID> instruments = new ArrayList<>(new TreeSet<>(marketData.allHeldInstrumentIds()));
            Set<String> currencies = new TreeSet<>(marketData.allHeldForeignCurrencies());
            parameters = withSettings(PriceTaskParameters.toJson(schedule.name(), instruments, currencies), schedule);
            for (int from = 0; from < instruments.size() || (from == 0 && !currencies.isEmpty()); from +=
                    INSTRUMENTS_PER_TASK) {
                List<UUID> batch = instruments.subList(
                        Math.min(from, instruments.size()), Math.min(from + INSTRUMENTS_PER_TASK, instruments.size()));
                // 환율은 첫 묶음에서 함께 받는다.
                tasks.add(new NewTask(
                        ids.next(), "INSTRUMENT_BATCH", "batch-" + (from / INSTRUMENTS_PER_TASK),
                        PriceTaskParameters.toJson(schedule.name(), batch, from == 0 ? currencies : Set.of())));
            }
        } else {
            parameters = withSettings("{\"schedule\":\"" + schedule.name() + "\"}", schedule);
            tasks.add(new NewTask(ids.next(), "SYSTEM", schedule.jobType().name(), parameters));
        }
        NewRequest request = new NewRequest(
                requestId, schedule.jobType(), TriggerSource.SCHEDULE, ExecutionMode.SPRING_BATCH, null, null,
                JobQueue.PRIORITY_BACKGROUND, parameters, null, false);
        if (tasks.isEmpty()) {
            queue.enqueueCancelled(request, "NO_ELIGIBLE_TARGETS", now);
        } else {
            queue.enqueue(request, tasks, now);
        }
        if (!schedules.recordFiring(schedule.id(), firing, schedule.configVersion(), requestId)) {
            // 다른 워커가 방금 같은 회차를 등록했다. 이 트랜잭션의 요청은 버린다.
            throw new DuplicateFiring();
        }
        return requestId;
    }

    /** 요청에 설정 버전과 최대 시도 횟수의 사본을 남긴다(ARCH 12.1). 바뀐 설정은 이후 요청부터 적용된다. */
    static String withSettings(String json, Schedule schedule) {
        String body = json.strip();
        String extra = "\"configVersion\":" + schedule.configVersion() + ",\"maxAttempts\":" + schedule.maxAttempts();
        return body.equals("{}") ? "{" + extra + "}" : body.substring(0, body.length() - 1) + "," + extra + "}";
    }

    /** 같은 회차가 이미 등록됐을 때 트랜잭션을 되돌리기 위한 신호. */
    static final class DuplicateFiring extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DuplicateFiring() {
            super(null, null, false, false);
        }
    }
}
