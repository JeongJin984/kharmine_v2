-- 신고 (DB 8장). 같은 신고자·대상·사유의 미처리(OPEN) 신고는 하나뿐이다: 생성 컬럼 + UNIQUE.
CREATE TABLE community_report (
    id BINARY(16) NOT NULL,
    reporter_user_id BINARY(16) NOT NULL,
    target_type VARCHAR(32) NOT NULL,
    target_id BINARY(16) NOT NULL,
    reason_code VARCHAR(32) NOT NULL,
    description TEXT NULL,
    status VARCHAR(32) NOT NULL,
    resolved_by BINARY(16) NULL,
    resolution_reason TEXT NULL,
    created_at DATETIME(6) NOT NULL,
    open_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin AS (IF(status = 'OPEN',
        CONCAT(HEX(reporter_user_id), ':', target_type, ':', HEX(target_id), ':', reason_code), NULL)) STORED,
    CONSTRAINT pk_community_report PRIMARY KEY (id),
    CONSTRAINT fk_community_report_reporter FOREIGN KEY (reporter_user_id) REFERENCES app_user (id),
    CONSTRAINT fk_community_report_resolver FOREIGN KEY (resolved_by) REFERENCES app_user (id),
    CONSTRAINT ck_community_report_target CHECK (target_type IN ('POST', 'COMMENT')),
    CONSTRAINT ck_community_report_reason CHECK (reason_code IN ('SPAM', 'ABUSE', 'PERSONAL_INFO', 'OTHER')),
    CONSTRAINT ck_community_report_status CHECK (status IN ('OPEN', 'RESOLVED', 'DISMISSED')),
    CONSTRAINT uq_community_report_open UNIQUE (open_key),
    INDEX ix_community_report_status (status, created_at DESC),
    INDEX ix_community_report_target (target_type, target_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
