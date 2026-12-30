-- 운영자 세션 관리 정보 (ADR 0039). 회원의 user_session_activity와 같은 모양이다.
-- 실제 세션 행은 SPRING_SESSION에 있지만 쿠키 이름과 세션에 담는 주체 종류가 달라 회원 세션과 서로 쓸 수 없다.
CREATE TABLE operator_session_activity (
    management_id BINARY(16) NOT NULL,
    framework_session_ref VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    operator_id BINARY(16) NOT NULL,
    authenticated_at DATETIME(6) NOT NULL,
    last_seen_at DATETIME(6) NOT NULL,
    absolute_expires_at DATETIME(6) NOT NULL,
    masked_ip VARCHAR(255) NULL,
    user_agent_summary VARCHAR(255) NULL,
    CONSTRAINT pk_operator_session_activity PRIMARY KEY (management_id),
    CONSTRAINT uq_operator_session_activity_ref UNIQUE (framework_session_ref),
    CONSTRAINT fk_operator_session_activity_operator FOREIGN KEY (operator_id) REFERENCES operator_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
