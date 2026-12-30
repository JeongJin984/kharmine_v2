-- 운영 작업을 한 사람을 운영자 계정으로 기록한다 (ADR 0039).
-- 예전 기록은 그때의 회원 계정(*_user_id, resolved_by, updated_by)을 그대로 가리킨다. 새 기록은 운영자 열에 쓴다.

-- 감사 로그: 작업자 종류에 OPERATOR를 더한다. 추가만 하는 표라 기존 행은 건드리지 않는다.
ALTER TABLE audit_log
    ADD COLUMN actor_operator_id BINARY(16) NULL AFTER actor_user_id;
ALTER TABLE audit_log DROP CHECK ck_audit_log_actor_type;
ALTER TABLE audit_log
    ADD CONSTRAINT ck_audit_log_actor_type CHECK (actor_type IN ('USER', 'OPERATOR', 'SYSTEM'));

-- 작업 요청: 운영자의 수동 실행은 OPERATOR, 회원의 화면 갱신은 USER.
ALTER TABLE job_request
    ADD COLUMN actor_operator_id BINARY(16) NULL AFTER actor_user_id,
    ADD CONSTRAINT fk_job_request_actor_operator FOREIGN KEY (actor_operator_id) REFERENCES operator_account (id);
ALTER TABLE job_request DROP CHECK ck_job_request_actor;
ALTER TABLE job_request
    ADD CONSTRAINT ck_job_request_actor CHECK (actor_type IN ('USER', 'OPERATOR', 'SYSTEM'));

ALTER TABLE job_operation
    MODIFY COLUMN actor_user_id BINARY(16) NULL,
    ADD COLUMN actor_operator_id BINARY(16) NULL AFTER actor_user_id,
    ADD CONSTRAINT fk_job_operation_actor_operator FOREIGN KEY (actor_operator_id) REFERENCES operator_account (id);

ALTER TABLE job_schedule_revision
    ADD COLUMN actor_operator_id BINARY(16) NULL AFTER actor_user_id,
    ADD CONSTRAINT fk_job_schedule_revision_actor_operator FOREIGN KEY (actor_operator_id) REFERENCES operator_account (id);

ALTER TABLE market_data_setting
    ADD COLUMN updated_by_operator_id BINARY(16) NULL AFTER updated_by,
    ADD CONSTRAINT fk_market_data_setting_updater_operator FOREIGN KEY (updated_by_operator_id) REFERENCES operator_account (id);

ALTER TABLE market_data_setting_revision
    ADD COLUMN actor_operator_id BINARY(16) NULL AFTER actor_user_id,
    ADD CONSTRAINT fk_market_data_setting_revision_actor_operator FOREIGN KEY (actor_operator_id) REFERENCES operator_account (id);

ALTER TABLE community_report
    ADD COLUMN resolved_by_operator_id BINARY(16) NULL AFTER resolved_by,
    ADD CONSTRAINT fk_community_report_resolver_operator FOREIGN KEY (resolved_by_operator_id) REFERENCES operator_account (id);

ALTER TABLE instrument_mapping_issue
    ADD COLUMN resolved_by_operator_id BINARY(16) NULL AFTER resolved_by,
    ADD CONSTRAINT fk_mapping_issue_resolver_operator FOREIGN KEY (resolved_by_operator_id) REFERENCES operator_account (id);
