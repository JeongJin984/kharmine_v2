-- 추가 리포트 발행본 (DB 6장). 불변. 고치려면 새 리비전. 본문은 S3에 있다.
CREATE TABLE portfolio_report_revision (
    id BINARY(16) NOT NULL,
    report_id BINARY(16) NOT NULL,
    revision_no INT NOT NULL,
    report_title VARCHAR(120) NOT NULL,
    report_summary VARCHAR(300) NULL,
    body_object_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    body_sha256 CHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    body_chars INT NOT NULL,
    outline_json JSON NOT NULL,
    reading_minutes INT NOT NULL,
    plan_version_id BINARY(16) NULL,
    created_by BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_portfolio_report_revision PRIMARY KEY (id),
    CONSTRAINT uq_report_revision_no UNIQUE (report_id, revision_no),
    CONSTRAINT uq_report_revision_body_key UNIQUE (body_object_key),
    CONSTRAINT fk_report_revision_report FOREIGN KEY (report_id) REFERENCES portfolio_report (id),
    CONSTRAINT fk_report_revision_plan FOREIGN KEY (plan_version_id) REFERENCES portfolio_plan_version (id),
    CONSTRAINT fk_report_revision_creator FOREIGN KEY (created_by) REFERENCES app_user (id),
    CONSTRAINT ck_report_revision_title CHECK (CHAR_LENGTH(report_title) BETWEEN 1 AND 120),
    CONSTRAINT ck_report_revision_chars CHECK (body_chars BETWEEN 0 AND 50000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
