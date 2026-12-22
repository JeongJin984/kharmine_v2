-- 세션 관리 정보 (DB 2장). 화면·API에는 세션 ID 원문 대신 management_id를 쓴다.
CREATE TABLE user_session_activity (
    management_id BINARY(16) NOT NULL,
    framework_session_ref VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    user_id BINARY(16) NOT NULL,
    authenticated_at DATETIME(6) NOT NULL,
    last_seen_at DATETIME(6) NOT NULL,
    absolute_expires_at DATETIME(6) NOT NULL,
    masked_ip VARCHAR(255) NULL,
    user_agent_summary VARCHAR(255) NULL,
    CONSTRAINT pk_user_session_activity PRIMARY KEY (management_id),
    CONSTRAINT uq_user_session_activity_ref UNIQUE (framework_session_ref),
    CONSTRAINT fk_user_session_activity_user FOREIGN KEY (user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
