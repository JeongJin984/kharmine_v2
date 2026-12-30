-- 2단계 인증은 운영자만 쓴다 (ADR 0018·0039). 회원 계정에 묶여 있던 등록 정보는 옮기지 않고 지운다.
-- 운영자는 새 계정으로 처음 로그인할 때 다시 등록한다.
DROP TABLE user_mfa_recovery_code;
DROP TABLE user_mfa;

CREATE TABLE operator_mfa (
    operator_id BINARY(16) NOT NULL,
    secret_ciphertext VARBINARY(255) NOT NULL,
    last_used_step BIGINT NOT NULL,
    enrolled_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_operator_mfa PRIMARY KEY (operator_id),
    CONSTRAINT fk_operator_mfa_operator FOREIGN KEY (operator_id) REFERENCES operator_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE operator_mfa_recovery_code (
    operator_id BINARY(16) NOT NULL,
    code_hash VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    used_at DATETIME(6) NULL,
    CONSTRAINT pk_operator_mfa_recovery_code PRIMARY KEY (operator_id, code_hash),
    CONSTRAINT fk_operator_mfa_recovery_code_mfa FOREIGN KEY (operator_id) REFERENCES operator_mfa (operator_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
