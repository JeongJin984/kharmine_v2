-- 감사 로그 (admin DB 2장). 추가만 한다. 런타임 계정에는 이 테이블의 UPDATE·DELETE 권한을 주지 않는다.
-- 토큰·비밀번호·계좌번호·원문을 넣지 않는다.
CREATE TABLE audit_log (
    id BINARY(16) NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    actor_type VARCHAR(32) NOT NULL,
    actor_user_id BINARY(16) NULL,
    action VARCHAR(255) NOT NULL,
    target_type VARCHAR(255) NOT NULL,
    target_id VARCHAR(255) NULL,
    outcome VARCHAR(32) NOT NULL,
    reason TEXT NULL,
    request_id VARCHAR(255) NULL,
    trace_id VARCHAR(255) NULL,
    sanitized_before JSON NULL,
    sanitized_after JSON NULL,
    CONSTRAINT pk_audit_log PRIMARY KEY (id),
    CONSTRAINT ck_audit_log_actor_type CHECK (actor_type IN ('USER', 'SYSTEM')),
    CONSTRAINT ck_audit_log_outcome CHECK (outcome IN ('SUCCESS', 'DENIED', 'FAILED')),
    INDEX ix_audit_log_occurred (occurred_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
