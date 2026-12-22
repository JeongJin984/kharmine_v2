-- 사용자 차단 (DB 8장). 차단한 사용자의 글·댓글은 피드에서 숨긴다.
CREATE TABLE user_block (
    blocker_user_id BINARY(16) NOT NULL,
    blocked_user_id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_user_block PRIMARY KEY (blocker_user_id, blocked_user_id),
    CONSTRAINT fk_user_block_blocker FOREIGN KEY (blocker_user_id) REFERENCES app_user (id),
    CONSTRAINT fk_user_block_blocked FOREIGN KEY (blocked_user_id) REFERENCES app_user (id),
    CONSTRAINT ck_user_block_self CHECK (blocker_user_id <> blocked_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
