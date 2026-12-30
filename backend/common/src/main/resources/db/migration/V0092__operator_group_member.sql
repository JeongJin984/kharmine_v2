-- 운영자의 그룹 소속 (ADR 0039). 운영 권한 = 소속 그룹 역할 권한의 합집합.
-- 회원 그룹(GROUP_MEMBERS)은 회원 전용이라 운영자를 넣지 않는다(유스케이스에서 막는다).
CREATE TABLE operator_group_member (
    group_id BINARY(16) NOT NULL,
    operator_id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT uq_operator_group_member UNIQUE (group_id, operator_id),
    CONSTRAINT fk_operator_group_member_group FOREIGN KEY (group_id) REFERENCES user_group (id),
    CONSTRAINT fk_operator_group_member_operator FOREIGN KEY (operator_id) REFERENCES operator_account (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
