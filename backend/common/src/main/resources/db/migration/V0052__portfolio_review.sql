-- 점검 기록 (DB 6장). 불변. 정정은 이전 기록을 가리키는 새 기록으로 남긴다.
CREATE TABLE portfolio_review (
    id BINARY(16) NOT NULL,
    portfolio_id BINARY(16) NOT NULL,
    plan_version_id BINARY(16) NOT NULL,
    reviewed_at DATETIME(6) NOT NULL,
    decision VARCHAR(32) NOT NULL,
    supporting_md TEXT NULL,
    opposing_md TEXT NULL,
    next_check_at DATETIME(6) NULL,
    correction_of_review_id BINARY(16) NULL,
    created_by BINARY(16) NOT NULL,
    CONSTRAINT pk_portfolio_review PRIMARY KEY (id),
    CONSTRAINT fk_review_portfolio FOREIGN KEY (portfolio_id) REFERENCES portfolio (id),
    CONSTRAINT fk_review_plan FOREIGN KEY (plan_version_id) REFERENCES portfolio_plan_version (id),
    CONSTRAINT fk_review_correction FOREIGN KEY (correction_of_review_id) REFERENCES portfolio_review (id),
    CONSTRAINT fk_review_creator FOREIGN KEY (created_by) REFERENCES app_user (id),
    CONSTRAINT ck_review_decision CHECK (decision IN ('KEEP', 'REVISE', 'ABANDON')),
    INDEX ix_review_portfolio (portfolio_id, reviewed_at DESC, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
