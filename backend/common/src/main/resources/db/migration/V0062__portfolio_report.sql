-- 추가 리포트 (DB 6장). 계획과 별개이고 목표·평가에 영향이 없다. 발행본 본문은 S3, 초안 본문은 DB.
-- published_sort_at: 미발행을 최근 발행순 맨 뒤로 보내고 keyset 인덱스를 쓰기 위한 생성 컬럼.
CREATE TABLE portfolio_report (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    portfolio_id BINARY(16) NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    status VARCHAR(32) NOT NULL,
    latest_revision_no INT NULL,
    latest_title VARCHAR(120) NULL,
    latest_summary VARCHAR(300) NULL,
    latest_published_at DATETIME(6) NULL,
    sort_title VARCHAR(120) NOT NULL,
    has_unpublished_draft BOOLEAN NOT NULL,
    deleted_at DATETIME(6) NULL,
    published_sort_at DATETIME(6) AS (IFNULL(latest_published_at, '1000-01-01 00:00:00')) STORED NOT NULL,
    CONSTRAINT pk_portfolio_report PRIMARY KEY (id),
    CONSTRAINT uq_portfolio_report_owner UNIQUE (id, owner_user_id),
    CONSTRAINT fk_portfolio_report_portfolio_owner FOREIGN KEY (portfolio_id, owner_user_id)
        REFERENCES portfolio (id, owner_user_id),
    CONSTRAINT ck_portfolio_report_status CHECK (status IN ('ACTIVE', 'ARCHIVED', 'DELETED')),
    INDEX ix_report_owner_published (owner_user_id, status, published_sort_at DESC, id DESC),
    INDEX ix_report_portfolio_published (portfolio_id, status, published_sort_at DESC, id DESC),
    INDEX ix_report_owner_updated (owner_user_id, status, updated_at DESC, id DESC),
    INDEX ix_report_owner_title (owner_user_id, status, sort_title, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
