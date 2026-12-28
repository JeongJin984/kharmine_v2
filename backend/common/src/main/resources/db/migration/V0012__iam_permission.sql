-- 권한 코드 (admin DB 1장). 마이그레이션으로만 등록한다.
CREATE TABLE iam_permission (
    code VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    description TEXT NOT NULL,
    CONSTRAINT pk_iam_permission PRIMARY KEY (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
