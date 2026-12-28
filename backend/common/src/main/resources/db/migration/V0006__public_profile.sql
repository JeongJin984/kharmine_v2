-- 공개 프로필 (DB 2장). 사용자와 1:1.
CREATE TABLE public_profile (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    user_id BINARY(16) NOT NULL,
    nickname VARCHAR(255) NOT NULL,
    visibility_status VARCHAR(32) NOT NULL,
    CONSTRAINT pk_public_profile PRIMARY KEY (id),
    CONSTRAINT uq_public_profile_user UNIQUE (user_id),
    CONSTRAINT fk_public_profile_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT ck_public_profile_visibility CHECK (visibility_status IN ('VISIBLE', 'HIDDEN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
