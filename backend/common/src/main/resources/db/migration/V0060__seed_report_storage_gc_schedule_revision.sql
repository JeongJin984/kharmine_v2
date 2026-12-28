-- 위 스케줄의 최초 설정 이력.
INSERT INTO job_schedule_revision (id, created_at, schedule_id, config_version, enabled, local_run_time,
    timezone, parameter_defaults, actor_user_id, reason)
SELECT UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), s.id, 1, s.enabled, s.local_run_time, s.timezone, s.parameter_defaults,
       NULL, '초기 설정'
FROM job_schedule s
WHERE s.name = 'DAILY_REPORT_STORAGE_GC'
  AND NOT EXISTS (SELECT 1 FROM job_schedule_revision r WHERE r.schedule_id = s.id AND r.config_version = 1);
