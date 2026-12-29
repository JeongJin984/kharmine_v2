-- 커뮤니티 글의 게시판(자유·종목·투자 논리)을 태그로 바꾼다 (ADR 0030). 정규화(NFC·공백 정리·소문자)는 앱에서 한다.
-- 태그는 글에 딸린 글자일 뿐 사용자별 목록이 없다. 글당 최대 10개(앱에서 검사).
CREATE TABLE community_post_tag (
    post_id BINARY(16) NOT NULL,
    normalized_name VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    display_name VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    position SMALLINT NOT NULL,
    CONSTRAINT pk_community_post_tag PRIMARY KEY (post_id, normalized_name),
    CONSTRAINT fk_community_post_tag_post FOREIGN KEY (post_id) REFERENCES community_post (id),
    CONSTRAINT ck_community_post_tag_name CHECK (CHAR_LENGTH(display_name) BETWEEN 1 AND 30),
    INDEX ix_community_post_tag_name (normalized_name, post_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 이미 쓴 글은 있던 게시판 이름을 태그로 받는다.
INSERT INTO community_post_tag (post_id, normalized_name, display_name, position)
SELECT p.id, b.name, b.name, 0
FROM community_post p
JOIN (SELECT 'GENERAL' AS board_type, '자유' AS name
      UNION ALL SELECT 'INSTRUMENT', '종목'
      UNION ALL SELECT 'THESIS', '투자 논리') b ON b.board_type = p.board_type;

-- 종목은 이제 어느 글에나 선택으로 단다.
ALTER TABLE community_post
    DROP CHECK ck_community_post_instrument,
    DROP CHECK ck_community_post_board,
    DROP INDEX ix_community_post_board,
    DROP COLUMN board_type;
