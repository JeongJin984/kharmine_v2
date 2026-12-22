-- 마지막 IAM 관리자 판단 때 잠그는 행 하나 (admin DB 1장, INV-18).
CREATE TABLE iam_guard (
    singleton_key VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    version INT NOT NULL,
    CONSTRAINT pk_iam_guard PRIMARY KEY (singleton_key),
    CONSTRAINT ck_iam_guard_singleton CHECK (singleton_key = 'GLOBAL')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
