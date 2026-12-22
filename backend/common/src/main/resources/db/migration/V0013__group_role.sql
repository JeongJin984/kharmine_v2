-- 그룹 ↔ 역할 (admin DB 1장).
CREATE TABLE group_role (
    group_id BINARY(16) NOT NULL,
    role_id BINARY(16) NOT NULL,
    CONSTRAINT uq_group_role UNIQUE (group_id, role_id),
    CONSTRAINT fk_group_role_group FOREIGN KEY (group_id) REFERENCES user_group (id),
    CONSTRAINT fk_group_role_role FOREIGN KEY (role_id) REFERENCES iam_role (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
