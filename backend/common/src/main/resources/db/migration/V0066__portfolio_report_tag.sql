-- 리포트-태그 연결 (DB 6장). 복합 FK로 남의 태그·남의 리포트 연결을 막는다. 리포트당 최대 10개(앱에서 검사).
CREATE TABLE portfolio_report_tag (
    report_id BINARY(16) NOT NULL,
    tag_id BINARY(16) NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    CONSTRAINT pk_portfolio_report_tag PRIMARY KEY (report_id, tag_id),
    CONSTRAINT fk_report_tag_link_tag FOREIGN KEY (tag_id, owner_user_id) REFERENCES report_tag (id, owner_user_id),
    CONSTRAINT fk_report_tag_link_report FOREIGN KEY (report_id, owner_user_id)
        REFERENCES portfolio_report (id, owner_user_id),
    INDEX ix_report_tag_link_tag (tag_id, report_id),
    INDEX ix_report_tag_link_owner (owner_user_id, tag_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
