-- 일별 종가 동기화 작업 (M9, ARCH 12.1 DAILY_CLOSE_SYNC_KST, 기본 08:00 KST = 미국 장 마감 뒤).
ALTER TABLE job_request DROP CHECK ck_job_request_type;
ALTER TABLE job_request ADD CONSTRAINT ck_job_request_type CHECK (job_type IN ('PRICE_REFRESH', 'PRICE_SYNC',
    'INSTRUMENT_SYNC', 'PORTFOLIO_RECALCULATE', 'BADGE_REBUILD', 'REPORT_STORAGE_GC', 'ACCOUNT_DELETION',
    'HOUSEKEEPING', 'DAILY_CLOSE_SYNC'));
ALTER TABLE job_schedule DROP CHECK ck_job_schedule_type;
ALTER TABLE job_schedule ADD CONSTRAINT ck_job_schedule_type CHECK (job_type IN ('PRICE_SYNC', 'INSTRUMENT_SYNC',
    'REPORT_STORAGE_GC', 'HOUSEKEEPING', 'DAILY_CLOSE_SYNC'));

INSERT IGNORE INTO job_schedule (id, created_at, updated_at, version, name, job_type, enabled, local_run_time,
    timezone, parameter_defaults, activated_at, last_planned_at, config_version)
VALUES
    (UUID_TO_BIN('018f0000-0000-7000-8000-000000000405'), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0,
     'DAILY_CLOSE_SYNC_KST', 'DAILY_CLOSE_SYNC', TRUE, '08:00:00', 'Asia/Seoul', JSON_OBJECT('maxAttempts', 3),
     UTC_TIMESTAMP(6), NULL, 1),
    -- 국내 장 마감 뒤에도 한 번 더: 국장만 볼 때 당일 값이 나온다.
    (UUID_TO_BIN('018f0000-0000-7000-8000-000000000406'), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0,
     'DAILY_CLOSE_SYNC_KR_KST', 'DAILY_CLOSE_SYNC', TRUE, '16:10:00', 'Asia/Seoul', JSON_OBJECT('maxAttempts', 3),
     UTC_TIMESTAMP(6), NULL, 1);
INSERT INTO job_schedule_revision (id, created_at, schedule_id, config_version, enabled, local_run_time,
    timezone, parameter_defaults, actor_user_id, reason)
SELECT UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), s.id, 1, s.enabled, s.local_run_time, s.timezone, s.parameter_defaults,
       NULL, '초기 설정'
FROM job_schedule s
WHERE s.name IN ('DAILY_CLOSE_SYNC_KST', 'DAILY_CLOSE_SYNC_KR_KST')
  AND NOT EXISTS (SELECT 1 FROM job_schedule_revision r WHERE r.schedule_id = s.id AND r.config_version = 1);
