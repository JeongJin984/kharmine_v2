-- 운영자 비밀번호 설정 링크의 일회용 토큰 (ADR 0039). 원문은 저장하지 않고 해시만 둔다.
CREATE TABLE operator_password_token (
    id BINARY(16) NOT NULL,
    operator_id BINARY(16) NOT NULL,
    token_hash VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_operator_password_token PRIMARY KEY (id),
    CONSTRAINT uq_operator_password_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_operator_password_token_operator FOREIGN KEY (operator_id) REFERENCES operator_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
