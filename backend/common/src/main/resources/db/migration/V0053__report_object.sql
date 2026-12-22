-- 리포트 본문 파일 추적 (DB 6장·6.1). 키에는 사용자 정보를 넣지 않는다. 소유자는 탈퇴 정리용이다.
CREATE TABLE report_object (
    object_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    sha256 CHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    byte_size INT NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    attached_at DATETIME(6) NULL,
    delete_after DATETIME(6) NULL,
    deleted_at DATETIME(6) NULL,
    CONSTRAINT pk_report_object PRIMARY KEY (object_key),
    CONSTRAINT fk_report_object_owner FOREIGN KEY (owner_user_id) REFERENCES app_user (id),
    CONSTRAINT ck_report_object_status CHECK (status IN ('PENDING', 'ATTACHED', 'DELETE_PENDING', 'DELETED')),
    INDEX ix_report_object_delete (status, delete_after),
    INDEX ix_report_object_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
