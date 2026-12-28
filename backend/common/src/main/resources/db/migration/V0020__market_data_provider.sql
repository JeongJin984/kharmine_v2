-- 시세 제공자 (DB 4장). 시세 키는 이 테이블에 두지 않는다(서버 비밀 설정).
CREATE TABLE market_data_provider (
    id BINARY(16) NOT NULL,
    code VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    mode VARCHAR(32) NOT NULL,
    capabilities JSON NOT NULL,
    active BOOLEAN NOT NULL,
    CONSTRAINT pk_market_data_provider PRIMARY KEY (id),
    CONSTRAINT uq_market_data_provider_code UNIQUE (code),
    CONSTRAINT ck_market_data_provider_mode CHECK (mode IN ('MOCK', 'LIVE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
