-- 기본 스케줄과 시세 설정 (ARCH 12.1, admin SPEC A6). 다시 실행해도 중복되지 않는다.
INSERT IGNORE INTO job_schedule (id, created_at, updated_at, version, name, job_type, enabled, local_run_time,
    timezone, parameter_defaults, activated_at, last_planned_at, config_version)
VALUES
    (UUID_TO_BIN('018f0000-0000-7000-8000-000000000401'), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0,
     'DAILY_PRICE_SYNC_KST', 'PRICE_SYNC', TRUE, '23:59:00', 'Asia/Seoul', JSON_OBJECT('maxAttempts', 3),
     UTC_TIMESTAMP(6), NULL, 1),
    (UUID_TO_BIN('018f0000-0000-7000-8000-000000000402'), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0,
     'DAILY_INSTRUMENT_SYNC', 'INSTRUMENT_SYNC', TRUE, '07:30:00', 'Asia/Seoul', JSON_OBJECT('maxAttempts', 3),
     UTC_TIMESTAMP(6), NULL, 1);
INSERT IGNORE INTO job_schedule_revision (id, created_at, schedule_id, config_version, enabled, local_run_time,
    timezone, parameter_defaults, actor_user_id, reason)
SELECT UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), id, 1, enabled, local_run_time, timezone, parameter_defaults, NULL,
       '초기 설정'
FROM job_schedule;
INSERT IGNORE INTO market_data_setting (singleton_key, price_cache_ttl_seconds, refresh_button_cooldown_seconds,
    updated_by, updated_at, version)
VALUES ('GLOBAL', 60, 30, NULL, UTC_TIMESTAMP(6), 1);
INSERT IGNORE INTO market_data_setting_revision (id, created_at, version, price_cache_ttl_seconds,
    refresh_button_cooldown_seconds, actor_user_id, reason)
VALUES (UUID_TO_BIN(UUID()), UTC_TIMESTAMP(6), 1, 60, 30, NULL, '초기 설정');
INSERT IGNORE INTO resource_lease (resource_type, resource_id, owner_token, lease_until, fencing_token)
VALUES ('PRICE_SYNC', UUID_TO_BIN('00000000-0000-0000-0000-000000000000'), NULL, NULL, 0);
