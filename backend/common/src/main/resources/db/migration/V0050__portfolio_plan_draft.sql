-- 계획 초안 (DB 6장). 포트폴리오당 1개. 합계가 100이 아니어도 저장된다.
CREATE TABLE portfolio_plan_draft (
    portfolio_id BINARY(16) NOT NULL,
    base_plan_version_id BINARY(16) NULL,
    targets_json JSON NOT NULL,
    report_title VARCHAR(120) NULL,
    report_summary VARCHAR(300) NULL,
    thesis_markdown MEDIUMTEXT NULL,
    change_reason TEXT NULL,
    default_tolerance_pp DECIMAL(9,6) NOT NULL DEFAULT 3,
    version INT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_portfolio_plan_draft PRIMARY KEY (portfolio_id),
    CONSTRAINT fk_plan_draft_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (id),
    CONSTRAINT fk_plan_draft_base FOREIGN KEY (base_plan_version_id) REFERENCES portfolio_plan_version (id),
    CONSTRAINT ck_plan_draft_body CHECK (thesis_markdown IS NULL OR CHAR_LENGTH(thesis_markdown) <= 50000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
