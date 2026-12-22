-- 그룹 소속 (admin DB 1장). 사용자 권한 = 소속 그룹 역할 권한의 합집합.
CREATE TABLE user_group_member (
    group_id BINARY(16) NOT NULL,
    user_id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uq_user_group_member UNIQUE (group_id, user_id),
    CONSTRAINT fk_user_group_member_group FOREIGN KEY (group_id) REFERENCES user_group (id),
    CONSTRAINT fk_user_group_member_user FOREIGN KEY (user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
