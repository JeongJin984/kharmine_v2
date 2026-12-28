-- 라벨을 숨길 종목 (DB 8장).
CREATE TABLE badge_hidden_instrument (
    user_id BINARY(16) NOT NULL,
    instrument_id BINARY(16) NOT NULL,
    CONSTRAINT pk_badge_hidden_instrument PRIMARY KEY (user_id, instrument_id),
    CONSTRAINT fk_badge_hidden_user FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT fk_badge_hidden_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
