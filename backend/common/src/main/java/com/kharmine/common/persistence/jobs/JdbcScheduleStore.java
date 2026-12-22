package com.kharmine.common.persistence.jobs;

import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.ScheduleStore;
import com.kharmine.common.domain.id.UuidV7;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcScheduleStore implements ScheduleStore {

    private final JdbcClient jdbc;

    JdbcScheduleStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Schedule> enabledSchedules() {
        return jdbc.sql("""
                        SELECT id, name, job_type, enabled, local_run_time, timezone, config_version, activated_at,
                               last_planned_at,
                               COALESCE(CAST(JSON_EXTRACT(parameter_defaults, '$.maxAttempts') AS SIGNED), 3)
                                   AS max_attempts
                        FROM job_schedule WHERE enabled = TRUE ORDER BY name
                        """)
                .query((rs, rowNum) -> {
                    LocalDateTime planned = rs.getObject("last_planned_at", LocalDateTime.class);
                    return new Schedule(
                            UuidV7.fromBytes(rs.getBytes("id")),
                            rs.getString("name"),
                            JobType.valueOf(rs.getString("job_type")),
                            rs.getBoolean("enabled"),
                            rs.getObject("local_run_time", LocalTime.class),
                            ZoneId.of(rs.getString("timezone")),
                            rs.getInt("config_version"),
                            rs.getObject("activated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            planned == null ? null : planned.toInstant(ZoneOffset.UTC),
                            rs.getInt("max_attempts"));
                })
                .list();
    }

    @Override
    public boolean recordFiring(UUID scheduleId, Instant scheduledFor, int configVersion, UUID jobRequestId) {
        return jdbc.sql("""
                        INSERT IGNORE INTO job_schedule_firing (schedule_id, scheduled_for, config_version,
                            job_request_id)
                        VALUES (?, ?, ?, ?)
                        """)
                .params(UuidV7.toBytes(scheduleId), utc(scheduledFor), configVersion, UuidV7.toBytes(jobRequestId))
                .update() == 1;
    }

    @Override
    public boolean firingExists(UUID scheduleId, Instant scheduledFor) {
        return jdbc.sql("SELECT COUNT(*) FROM job_schedule_firing WHERE schedule_id = ? AND scheduled_for = ?")
                .params(UuidV7.toBytes(scheduleId), utc(scheduledFor))
                .query(Integer.class)
                .single() > 0;
    }

    @Override
    public void markPlanned(UUID scheduleId, Instant plannedUntil) {
        jdbc.sql("""
                        UPDATE job_schedule SET last_planned_at = ?
                        WHERE id = ? AND (last_planned_at IS NULL OR last_planned_at < ?)
                        """)
                .params(utc(plannedUntil), UuidV7.toBytes(scheduleId), utc(plannedUntil))
                .update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
