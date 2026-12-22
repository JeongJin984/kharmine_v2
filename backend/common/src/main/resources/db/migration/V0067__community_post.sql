-- 커뮤니티 글 (DB 8장). 공개 응답에는 author_user_id를 넣지 않고 public_profile_id와 닉네임만 낸다.
CREATE TABLE community_post (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    author_user_id BINARY(16) NOT NULL,
    public_profile_id BINARY(16) NOT NULL,
    board_type VARCHAR(32) NOT NULL,
    instrument_id BINARY(16) NULL,
    title VARCHAR(120) NOT NULL,
    body_markdown MEDIUMTEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    edited_at DATETIME(6) NULL,
    CONSTRAINT pk_community_post PRIMARY KEY (id),
    CONSTRAINT fk_community_post_author FOREIGN KEY (author_user_id) REFERENCES app_user (id),
    CONSTRAINT fk_community_post_profile FOREIGN KEY (public_profile_id) REFERENCES public_profile (id),
    CONSTRAINT fk_community_post_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT ck_community_post_board CHECK (board_type IN ('GENERAL', 'INSTRUMENT', 'THESIS')),
    CONSTRAINT ck_community_post_instrument CHECK (
        (board_type = 'INSTRUMENT' AND instrument_id IS NOT NULL)
        OR (board_type <> 'INSTRUMENT' AND instrument_id IS NULL)),
    CONSTRAINT ck_community_post_title CHECK (CHAR_LENGTH(title) BETWEEN 1 AND 120),
    CONSTRAINT ck_community_post_body CHECK (CHAR_LENGTH(body_markdown) <= 20000),
    CONSTRAINT ck_community_post_status CHECK (status IN ('VISIBLE', 'HIDDEN', 'DELETED')),
    INDEX ix_community_post_board (board_type, status, created_at DESC, id DESC),
    INDEX ix_community_post_instrument (instrument_id, status, created_at DESC, id DESC),
    INDEX ix_community_post_feed (status, created_at DESC, id DESC),
    INDEX ix_community_post_author (author_user_id, created_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
