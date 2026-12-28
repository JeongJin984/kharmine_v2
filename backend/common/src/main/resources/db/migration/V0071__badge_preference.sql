-- 라벨 공개 설정 (DB 8장). 기본은 꺼짐이다. 설정이 바뀔 때마다 consent_version이 올라 이전 라벨이 무효가 된다.
CREATE TABLE badge_preference (
    user_id BINARY(16) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    consent_version INT NOT NULL,
    version INT NOT NULL,
    CONSTRAINT pk_badge_preference PRIMARY KEY (user_id),
    CONSTRAINT fk_badge_preference_user FOREIGN KEY (user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
