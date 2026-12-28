package com.kharmine.common.application.jobs;

import com.kharmine.common.application.jobs.JobQueue.JobType;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/** 스케줄과 회차 (DB 9.1 job_schedule·job_schedule_firing). */
public interface ScheduleStore {

    record Schedule(
            UUID id,
            String name,
            JobType jobType,
            boolean enabled,
            LocalTime localRunTime,
            ZoneId timezone,
            int configVersion,
            Instant activatedAt,
            Instant lastPlannedAt,
            /** 최대 시도 횟수(최초 포함, 1~5). 회차 요청의 고정 파라미터로 복사한다(admin SPEC A6). */
            int maxAttempts) {
    }

    List<Schedule> enabledSchedules();

    /**
     * 회차를 등록한다. 같은 (스케줄, 회차 시각)이 이미 있으면 false(다른 워커·이전 기동이 이미 등록함).
     * 요청 행이 먼저 있어야 한다(FK).
     */
    boolean recordFiring(UUID scheduleId, Instant scheduledFor, int configVersion, UUID jobRequestId);

    boolean firingExists(UUID scheduleId, Instant scheduledFor);

    void markPlanned(UUID scheduleId, Instant plannedUntil);
}
