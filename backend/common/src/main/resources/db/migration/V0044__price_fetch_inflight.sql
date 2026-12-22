-- 종목별 single-flight 표시 (DB 9.1). 만료되면 다른 작업이 가져간다.
CREATE TABLE price_fetch_inflight (
    instrument_id BINARY(16) NOT NULL,
    job_request_id BINARY(16) NOT NULL,
    started_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_price_fetch_inflight PRIMARY KEY (instrument_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
