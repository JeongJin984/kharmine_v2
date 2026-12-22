package com.kharmine.common.application.jobs;

import com.kharmine.common.application.jobs.JobQueue.JobType;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 스케줄·시세 설정 화면 (admin SPEC A6, DB 9.1). 바꿀 때마다 이력 행(불변)을 남긴다. 구현은 persistence 패키지.
 */
public interface ScheduleAdminStore {

    record ScheduleRow(
            UUID id, String name, JobType jobType, boolean enabled, LocalTime localRunTime, String timezone,
            int maxAttempts, int configVersion, int version, Instant activatedAt, Instant lastPlannedAt,
            Instant lastFiringAt, UUID lastFiringRequestId) {
    }

    record ScheduleRevision(
            int configVersion, boolean enabled, LocalTime localRunTime, String timezone, String parameterDefaults,
            String actorNickname, String reason, Instant createdAt) {
    }

    record MarketDataSetting(int priceCacheTtlSeconds, int refreshButtonCooldownSeconds, int version, Instant updatedAt,
            String updatedByNickname) {
    }

    record SettingRevision(int version, int priceCacheTtlSeconds, int refreshButtonCooldownSeconds, String actorNickname,
            String reason, Instant createdAt) {
    }

    List<ScheduleRow> schedules();

    Optional<ScheduleRow> schedule(UUID scheduleId);

    Optional<ScheduleRow> lockSchedule(UUID scheduleId);

    List<ScheduleRevision> revisions(UUID scheduleId);

    /**
     * 버전이 같을 때만 바꾼다. 설정 버전을 올리고 이력 행을 남긴다. {@code reactivate}면 활성화 시각을 지금으로 바꿔 꺼져 있던
     * 동안의 회차를 되살리지 않는다.
     */
    boolean updateSchedule(
            UUID scheduleId, int expectedVersion, boolean enabled, LocalTime localRunTime, int maxAttempts,
            boolean reactivate, UUID actorUserId, String reason, UUID revisionId, Instant now);

    MarketDataSetting setting();

    List<SettingRevision> settingRevisions(int limit);

    boolean updateSetting(
            int expectedVersion, int priceCacheTtlSeconds, int refreshButtonCooldownSeconds, UUID actorUserId,
            String reason, UUID revisionId, Instant now);
}
