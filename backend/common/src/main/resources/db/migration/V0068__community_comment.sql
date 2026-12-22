-- 커뮤니티 댓글 (DB 8장). 대댓글은 1단계다: 부모는 같은 글의 최상위 댓글이어야 한다(복합 FK + 앱 검사).
CREATE TABLE community_comment (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    post_id BINARY(16) NOT NULL,
    author_user_id BINARY(16) NOT NULL,
    parent_comment_id BINARY(16) NULL,
    body_markdown TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    edited_at DATETIME(6) NULL,
    CONSTRAINT pk_community_comment PRIMARY KEY (id),
    CONSTRAINT uq_community_comment_post UNIQUE (id, post_id),
    CONSTRAINT fk_community_comment_post FOREIGN KEY (post_id) REFERENCES community_post (id),
    CONSTRAINT fk_community_comment_author FOREIGN KEY (author_user_id) REFERENCES app_user (id),
    CONSTRAINT fk_community_comment_parent FOREIGN KEY (parent_comment_id, post_id)
        REFERENCES community_comment (id, post_id),
    CONSTRAINT ck_community_comment_body CHECK (CHAR_LENGTH(body_markdown) BETWEEN 1 AND 2000),
    CONSTRAINT ck_community_comment_status CHECK (status IN ('VISIBLE', 'HIDDEN', 'DELETED')),
    INDEX ix_community_comment_post (post_id, status, created_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
