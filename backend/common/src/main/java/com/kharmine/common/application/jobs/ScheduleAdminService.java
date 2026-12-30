package com.kharmine.common.application.jobs;

import com.kharmine.common.application.admin.OperatorGuard;
import com.kharmine.common.application.iam.AuditLog;
import com.kharmine.common.application.jobs.ScheduleAdminStore.MarketDataSetting;
import com.kharmine.common.application.jobs.ScheduleAdminStore.ScheduleRevision;
import com.kharmine.common.application.jobs.ScheduleAdminStore.ScheduleRow;
import com.kharmine.common.application.jobs.ScheduleAdminStore.SettingRevision;
import com.kharmine.common.application.support.Ids;
import com.kharmine.common.domain.error.DomainException;
import com.kharmine.common.domain.error.ErrorCode;
import com.kharmine.common.domain.iam.Permissions;
import java.time.Clock;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 스케줄·시세 설정 변경 (admin SPEC A6). {@code batch:configure} + 사유, 화면에서 재인증·버전을 확인한다.
 * 바꾼 설정은 이후 요청부터 적용되고 실행 중인 작업에는 영향이 없다(요청마다 설정 사본을 저장하므로). 시간대는 P0에서
 * Asia/Seoul로 고정이고, 임의 cron·SQL·URL은 받지 않는다. 접속·응답 제한 시간은 화면에서 바꿀 수 없다.
 */
@Service
public class ScheduleAdminService {

    public static final int MIN_ATTEMPTS = 1;
    public static final int MAX_ATTEMPTS = 5;
    public static final int MIN_CACHE_TTL = 30;
    public static final int MAX_CACHE_TTL = 600;
    public static final int MIN_COOLDOWN = 10;
    public static final int MAX_COOLDOWN = 300;

    public record ScheduleDetail(ScheduleRow schedule, List<ScheduleRevision> revisions) {
    }

    /** 48시간 보충 기간이 지나 자동으로 채우지 못한 회차(admin SPEC A6). 운영자가 수동 시세 갱신으로 처리한다. */
    public record MissedFiring(UUID scheduleId, String scheduleName, java.time.Instant scheduledFor) {
    }

    /** 누락 회차를 찾아보는 기간(이보다 오래된 회차는 표시하지 않는다). */
    static final java.time.Duration MISSED_LOOKBACK = java.time.Duration.ofDays(14);

    private final ScheduleAdminStore store;
    private final ScheduleStore firings;
    private final OperatorGuard guard;
    private final AuditLog audit;
    private final Ids ids;
    private final Clock clock;

    public ScheduleAdminService(
            ScheduleAdminStore store, ScheduleStore firings, OperatorGuard guard, AuditLog audit, Ids ids, Clock clock) {
        this.store = store;
        this.firings = firings;
        this.guard = guard;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ScheduleRow> schedules() {
        return store.schedules();
    }

    @Transactional(readOnly = true)
    public ScheduleDetail schedule(UUID scheduleId) {
        ScheduleRow row = store.schedule(scheduleId).orElseThrow(OperatorGuard::notFound);
        return new ScheduleDetail(row, store.revisions(scheduleId));
    }

    /** 켜진 스케줄의 회차 가운데 48시간이 지났는데 등록되지 않은 것(최근 14일). */
    @Transactional(readOnly = true)
    public List<MissedFiring> missedFirings() {
        java.time.Instant now = clock.instant();
        java.time.Instant cutoff = now.minus(SchedulePlanner.CATCH_UP_WINDOW);
        List<MissedFiring> missed = new java.util.ArrayList<>();
        for (ScheduleRow schedule : store.schedules()) {
            if (!schedule.enabled()) {
                continue;
            }
            java.time.ZoneId zone = java.time.ZoneId.of(schedule.timezone());
            java.time.Instant from = now.minus(MISSED_LOOKBACK);
            if (schedule.activatedAt().isAfter(from)) {
                from = schedule.activatedAt();
            }
            for (java.time.LocalDate day = from.atZone(zone).toLocalDate();
                    !day.isAfter(cutoff.atZone(zone).toLocalDate()); day = day.plusDays(1)) {
                java.time.Instant firing = day.atTime(schedule.localRunTime()).atZone(zone).toInstant();
                if (firing.isAfter(from) && !firing.isAfter(cutoff) && !firings.firingExists(schedule.id(), firing)) {
                    missed.add(new MissedFiring(schedule.id(), schedule.name(), firing));
                }
            }
        }
        return missed;
    }

    @Transactional(readOnly = true)
    public MarketDataSetting setting() {
        return store.setting();
    }

    @Transactional(readOnly = true)
    public List<SettingRevision> settingRevisions() {
        return store.settingRevisions(20);
    }

    @Transactional
    public void updateSchedule(
            UUID actorId, UUID scheduleId, int expectedVersion, boolean enabled, String localRunTime, int maxAttempts,
            String reason, String requestId) {
        guard.require(actorId, Permissions.BATCH_CONFIGURE);
        String why = OperatorGuard.reason(reason);
        ScheduleRow before = store.lockSchedule(scheduleId).orElseThrow(OperatorGuard::notFound);
        LocalTime time = parseTime(localRunTime);
        if (maxAttempts < MIN_ATTEMPTS || maxAttempts > MAX_ATTEMPTS) {
            throw invalid("최대 시도 횟수는 " + MIN_ATTEMPTS + "~" + MAX_ATTEMPTS + "회입니다.", "maxAttempts");
        }
        // 다시 켤 때는 꺼져 있던 동안의 회차를 되살리지 않는다(48시간 보충은 서비스가 멈췄을 때를 위한 것).
        boolean reactivate = enabled && !before.enabled();
        if (!store.updateSchedule(scheduleId, expectedVersion, enabled, time, maxAttempts, reactivate, actorId, why,
                ids.next(), clock.instant())) {
            throw new DomainException(ErrorCode.VERSION_CONFLICT, "다른 사람이 먼저 바꿨습니다.");
        }
        audit.operatorSuccess(actorId, "SCHEDULE_UPDATE", "SCHEDULE", scheduleId.toString(), why, requestId,
                Map.of("enabled", before.enabled(), "localRunTime", before.localRunTime().toString(),
                        "maxAttempts", before.maxAttempts(), "configVersion", before.configVersion()),
                Map.of("enabled", enabled, "localRunTime", time.toString(), "maxAttempts", maxAttempts,
                        "configVersion", before.configVersion() + 1));
    }

    /** 화면 시세 캐시와 갱신 버튼 간격. api·worker가 짧은 주기로 다시 읽는다. */
    @Transactional
    public void updateSetting(
            UUID actorId, int expectedVersion, int priceCacheTtlSeconds, int refreshButtonCooldownSeconds, String reason,
            String requestId) {
        guard.require(actorId, Permissions.BATCH_CONFIGURE);
        String why = OperatorGuard.reason(reason);
        if (priceCacheTtlSeconds < MIN_CACHE_TTL || priceCacheTtlSeconds > MAX_CACHE_TTL) {
            throw invalid("화면 시세 캐시는 " + MIN_CACHE_TTL + "~" + MAX_CACHE_TTL + "초입니다.", "priceCacheTtlSeconds");
        }
        if (refreshButtonCooldownSeconds < MIN_COOLDOWN || refreshButtonCooldownSeconds > MAX_COOLDOWN) {
            throw invalid("갱신 버튼 간격은 " + MIN_COOLDOWN + "~" + MAX_COOLDOWN + "초입니다.", "refreshButtonCooldownSeconds");
        }
        MarketDataSetting before = store.setting();
        if (!store.updateSetting(expectedVersion, priceCacheTtlSeconds, refreshButtonCooldownSeconds, actorId, why,
                ids.next(), clock.instant())) {
            throw new DomainException(ErrorCode.VERSION_CONFLICT, "다른 사람이 먼저 바꿨습니다.");
        }
        audit.operatorSuccess(actorId, "MARKET_DATA_SETTING_UPDATE", "MARKET_DATA_SETTING", "GLOBAL", why, requestId,
                Map.of("priceCacheTtlSeconds", before.priceCacheTtlSeconds(),
                        "refreshButtonCooldownSeconds", before.refreshButtonCooldownSeconds()),
                Map.of("priceCacheTtlSeconds", priceCacheTtlSeconds,
                        "refreshButtonCooldownSeconds", refreshButtonCooldownSeconds));
    }

    private static LocalTime parseTime(String value) {
        try {
            return LocalTime.parse(value == null ? "" : value.strip()).withSecond(0).withNano(0);
        } catch (java.time.format.DateTimeParseException e) {
            throw invalid("실행 시각은 HH:mm 형식입니다.", "localRunTime");
        }
    }

    private static DomainException invalid(String message, String field) {
        return new DomainException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
