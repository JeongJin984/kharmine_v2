-- 추가 리포트 초안 (DB 6장). 리포트당 1개, ETag draft-vN.
CREATE TABLE portfolio_report_draft (
    report_id BINARY(16) NOT NULL,
    base_revision_no INT NULL,
    report_title VARCHAR(120) NULL,
    report_summary VARCHAR(300) NULL,
    body_markdown MEDIUMTEXT NULL,
    version INT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_portfolio_report_draft PRIMARY KEY (report_id),
    CONSTRAINT fk_report_draft_report FOREIGN KEY (report_id) REFERENCES portfolio_report (id),
    CONSTRAINT ck_report_draft_body CHECK (body_markdown IS NULL OR CHAR_LENGTH(body_markdown) <= 50000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
