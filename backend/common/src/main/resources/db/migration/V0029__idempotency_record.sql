-- 멱등키 기록 (DB 9.1, REST_API 1.9). 수명 24시간.
-- 고유 키 네 컬럼의 합이 InnoDB 인덱스 한도(3072바이트)를 넘지 않도록 ASCII로 둔다(값은 모두 ASCII로 검증한다).
CREATE TABLE idempotency_record (
    actor_scope VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    method VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    route VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash VARCHAR(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    result_ref VARCHAR(255) NULL,
    expires_at DATETIME(6) NOT NULL,
    CONSTRAINT uq_idempotency_record UNIQUE (actor_scope, method, route, idempotency_key),
    INDEX ix_idempotency_record_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
