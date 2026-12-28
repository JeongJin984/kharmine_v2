-- 역할 ↔ 권한 (admin DB 1장).
CREATE TABLE role_permission (
    role_id BINARY(16) NOT NULL,
    permission_code VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    CONSTRAINT uq_role_permission UNIQUE (role_id, permission_code),
    CONSTRAINT fk_role_permission_role FOREIGN KEY (role_id) REFERENCES iam_role (id),
    CONSTRAINT fk_role_permission_permission FOREIGN KEY (permission_code) REFERENCES iam_permission (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
