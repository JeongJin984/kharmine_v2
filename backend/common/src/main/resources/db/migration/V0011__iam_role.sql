-- 역할 (admin DB 1장).
CREATE TABLE iam_role (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    code VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    name VARCHAR(255) NOT NULL,
    built_in BOOLEAN NOT NULL,
    CONSTRAINT pk_iam_role PRIMARY KEY (id),
    CONSTRAINT uq_iam_role_code UNIQUE (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
