-- AI 연결 키 (SPEC 11.1, ADR 0031). 원문은 만들 때 한 번만 보여 주고 SHA-256 해시만 둔다.
CREATE TABLE ai_access_key (
    id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    name VARCHAR(40) NOT NULL,
    key_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    key_hint VARCHAR(4) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    last_used_at DATETIME(6) NULL,
    CONSTRAINT pk_ai_access_key PRIMARY KEY (id),
    CONSTRAINT uq_ai_access_key_hash UNIQUE (key_hash),
    CONSTRAINT fk_ai_access_key_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT ck_ai_access_key_name CHECK (CHAR_LENGTH(name) BETWEEN 1 AND 40),
    CONSTRAINT ck_ai_access_key_expiry CHECK (expires_at > created_at),
    INDEX ix_ai_access_key_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 마지막으로 AI가 저장한 초안인지. 사람이 저장하거나 발행하면 풀린다.
ALTER TABLE portfolio_plan_draft
    ADD COLUMN ai_written BOOLEAN NOT NULL DEFAULT FALSE AFTER default_tolerance_pp;
