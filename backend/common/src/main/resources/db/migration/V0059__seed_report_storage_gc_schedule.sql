-- 리포트 파일 정리 스케줄 (ARCH 12장 DAILY_REPORT_STORAGE_GC, 기본 04:00 KST). 다시 실행해도 중복되지 않는다.
INSERT IGNORE INTO job_schedule (id, created_at, updated_at, version, name, job_type, enabled, local_run_time,
    timezone, parameter_defaults, activated_at, last_planned_at, config_version)
VALUES
    (UUID_TO_BIN('018f0000-0000-7000-8000-000000000403'), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), 0,
     'DAILY_REPORT_STORAGE_GC', 'REPORT_STORAGE_GC', TRUE, '04:00:00', 'Asia/Seoul', JSON_OBJECT('maxAttempts', 3),
     UTC_TIMESTAMP(6), NULL, 1);
