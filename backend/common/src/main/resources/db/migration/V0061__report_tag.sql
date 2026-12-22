-- 리포트 태그 (DB 6장). 사용자별로 관리한다. 정규화(NFC·공백 정리·소문자)는 앱에서 하고 콜레이션에 기대지 않는다.
CREATE TABLE report_tag (
    id BINARY(16) NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    display_name VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    normalized_name VARCHAR(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    CONSTRAINT pk_report_tag PRIMARY KEY (id),
    CONSTRAINT uq_report_tag_name UNIQUE (owner_user_id, normalized_name),
    CONSTRAINT uq_report_tag_owner UNIQUE (id, owner_user_id),
    CONSTRAINT fk_report_tag_owner FOREIGN KEY (owner_user_id) REFERENCES app_user (id),
    CONSTRAINT ck_report_tag_name CHECK (CHAR_LENGTH(display_name) BETWEEN 1 AND 30)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
