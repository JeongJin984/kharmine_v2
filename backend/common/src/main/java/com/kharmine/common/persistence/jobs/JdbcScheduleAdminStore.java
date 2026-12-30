package com.kharmine.common.persistence.jobs;

import static com.kharmine.common.persistence.Sql.bytes;
import static com.kharmine.common.persistence.Sql.instant;
import static com.kharmine.common.persistence.Sql.utc;
import static com.kharmine.common.persistence.Sql.uuid;

import com.kharmine.common.application.jobs.JobQueue.JobType;
import com.kharmine.common.application.jobs.ScheduleAdminStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcScheduleAdminStore implements ScheduleAdminStore {

    private static final String SCHEDULE_COLUMNS = """
            SELECT s.id, s.name, s.job_type, s.enabled, s.local_run_time, s.timezone, s.config_version, s.version,
                   s.activated_at, s.last_planned_at,
                   COALESCE(CAST(JSON_EXTRACT(s.parameter_defaults, '$.maxAttempts') AS SIGNED), 3) AS max_attempts,
                   (SELECT MAX(f.scheduled_for) FROM job_schedule_firing f WHERE f.schedule_id = s.id) AS last_firing_at,
                   (SELECT f.job_request_id FROM job_schedule_firing f WHERE f.schedule_id = s.id
                    ORDER BY f.scheduled_for DESC LIMIT 1) AS last_firing_request_id
            FROM job_schedule s
            """;

    private final JdbcClient jdbc;

    JdbcScheduleAdminStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<ScheduleRow> schedules() {
        return jdbc.sql(SCHEDULE_COLUMNS + " ORDER BY s.name").query(JdbcScheduleAdminStore::schedule).list();
    }

    @Override
    public Optional<ScheduleRow> schedule(UUID scheduleId) {
        return jdbc.sql(SCHEDULE_COLUMNS + " WHERE s.id = ?").param(bytes(scheduleId))
                .query(JdbcScheduleAdminStore::schedule).optional();
    }

    @Override
    public Optional<ScheduleRow> lockSchedule(UUID scheduleId) {
        boolean exists = jdbc.sql("SELECT id FROM job_schedule WHERE id = ? FOR UPDATE")
                .param(bytes(scheduleId)).query(byte[].class).optional().isPresent();
        return exists ? schedule(scheduleId) : Optional.empty();
    }

    private static ScheduleRow schedule(ResultSet rs, int rowNum) throws SQLException {
        return new ScheduleRow(
                uuid(rs, "id"), rs.getString("name"), JobType.valueOf(rs.getString("job_type")), rs.getBoolean("enabled"),
                rs.getObject("local_run_time", LocalTime.class), rs.getString("timezone"), rs.getInt("max_attempts"),
                rs.getInt("config_version"), rs.getInt("version"), instant(rs, "activated_at"),
                instant(rs, "last_planned_at"), instant(rs, "last_firing_at"), uuid(rs, "last_firing_request_id"));
    }

    @Override
    public List<ScheduleRevision> revisions(UUID scheduleId) {
        return jdbc.sql("""
                        SELECT r.config_version, r.enabled, r.local_run_time, r.timezone,
                               CAST(r.parameter_defaults AS CHAR) AS parameter_defaults,
                               COALESCE(op.name, p.nickname) AS nickname, r.reason, r.created_at
                        FROM job_schedule_revision r
                        LEFT JOIN public_profile p ON p.user_id = r.actor_user_id
                        LEFT JOIN operator_account op ON op.id = r.actor_operator_id
                        WHERE r.schedule_id = ? ORDER BY r.config_version DESC
                        """)
                .param(bytes(scheduleId))
                .query((rs, n) -> new ScheduleRevision(
                        rs.getInt("config_version"), rs.getBoolean("enabled"),
                        rs.getObject("local_run_time", LocalTime.class), rs.getString("timezone"),
                        rs.getString("parameter_defaults"), rs.getString("nickname"), rs.getString("reason"),
                        instant(rs, "created_at")))
                .list();
    }

    @Override
    @Transactional
    public boolean updateSchedule(
            UUID scheduleId, int expectedVersion, boolean enabled, LocalTime localRunTime, int maxAttempts,
            boolean reactivate, UUID actorUserId, String reason, UUID revisionId, Instant now) {
        int updated = jdbc.sql("""
                        UPDATE job_schedule
                        SET enabled = ?, local_run_time = ?, parameter_defaults = JSON_SET(
                                COALESCE(parameter_defaults, JSON_OBJECT()), '$.maxAttempts', ?),
                            config_version = config_version + 1, version = version + 1, updated_at = ?,
                            activated_at = IF(?, ?, activated_at)
                        WHERE id = ? AND version = ?
                        """)
                .params(enabled, localRunTime, maxAttempts, utc(now), reactivate, utc(now), bytes(scheduleId),
                        expectedVersion)
                .update();
        if (updated != 1) {
            return false;
        }
        jdbc.sql("""
                        INSERT INTO job_schedule_revision (id, created_at, schedule_id, config_version, enabled,
                            local_run_time, timezone, parameter_defaults, actor_operator_id, reason)
                        SELECT ?, ?, id, config_version, enabled, local_run_time, timezone, parameter_defaults, ?, ?
                        FROM job_schedule WHERE id = ?
                        """)
                .params(bytes(revisionId), utc(now), bytes(actorUserId), reason, bytes(scheduleId))
                .update();
        return true;
    }

    @Override
    public MarketDataSetting setting() {
        return jdbc.sql("""
                        SELECT s.price_cache_ttl_seconds, s.refresh_button_cooldown_seconds, s.version, s.updated_at,
                               COALESCE(op.name, p.nickname) AS nickname
                        FROM market_data_setting s
                        LEFT JOIN public_profile p ON p.user_id = s.updated_by
                        LEFT JOIN operator_account op ON op.id = s.updated_by_operator_id
                        WHERE s.singleton_key = 'GLOBAL'
                        """)
                .query((rs, n) -> new MarketDataSetting(
                        rs.getInt("price_cache_ttl_seconds"), rs.getInt("refresh_button_cooldown_seconds"),
                        rs.getInt("version"), instant(rs, "updated_at"), rs.getString("nickname")))
                .single();
    }

    @Override
    public List<SettingRevision> settingRevisions(int limit) {
        return jdbc.sql("""
                        SELECT r.version, r.price_cache_ttl_seconds, r.refresh_button_cooldown_seconds,
                               COALESCE(op.name, p.nickname) AS nickname, r.reason, r.created_at
                        FROM market_data_setting_revision r
                        LEFT JOIN public_profile p ON p.user_id = r.actor_user_id
                        LEFT JOIN operator_account op ON op.id = r.actor_operator_id
                        ORDER BY r.version DESC LIMIT ?
                        """)
                .param(limit)
                .query((rs, n) -> new SettingRevision(
                        rs.getInt("version"), rs.getInt("price_cache_ttl_seconds"),
                        rs.getInt("refresh_button_cooldown_seconds"), rs.getString("nickname"), rs.getString("reason"),
                        instant(rs, "created_at")))
                .list();
    }

    @Override
    @Transactional
    public boolean updateSetting(
            int expectedVersion, int priceCacheTtlSeconds, int refreshButtonCooldownSeconds, UUID actorUserId,
            String reason, UUID revisionId, Instant now) {
        int updated = jdbc.sql("""
                        UPDATE market_data_setting
                        SET price_cache_ttl_seconds = ?, refresh_button_cooldown_seconds = ?, updated_by = NULL,
                            updated_by_operator_id = ?, updated_at = ?, version = version + 1
                        WHERE singleton_key = 'GLOBAL' AND version = ?
                        """)
                .params(priceCacheTtlSeconds, refreshButtonCooldownSeconds, bytes(actorUserId), utc(now), expectedVersion)
                .update();
        if (updated != 1) {
            return false;
        }
        jdbc.sql("""
                        INSERT INTO market_data_setting_revision (id, created_at, version, price_cache_ttl_seconds,
                            refresh_button_cooldown_seconds, actor_operator_id, reason)
                        SELECT ?, ?, version, price_cache_ttl_seconds, refresh_button_cooldown_seconds, ?, ?
                        FROM market_data_setting WHERE singleton_key = 'GLOBAL'
                        """)
                .params(bytes(revisionId), utc(now), bytes(actorUserId), reason)
                .update();
        return true;
    }
}
