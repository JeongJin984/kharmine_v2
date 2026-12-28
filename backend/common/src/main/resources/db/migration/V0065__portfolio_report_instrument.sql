-- 추가 리포트의 관련 종목 (DB 6장). 목록 필터용. 리포트당 최대 10개(앱에서 검사).
CREATE TABLE portfolio_report_instrument (
    report_id BINARY(16) NOT NULL,
    instrument_id BINARY(16) NOT NULL,
    CONSTRAINT pk_portfolio_report_instrument PRIMARY KEY (report_id, instrument_id),
    CONSTRAINT fk_report_instrument_report FOREIGN KEY (report_id) REFERENCES portfolio_report (id),
    CONSTRAINT fk_report_instrument_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    INDEX ix_report_instrument_instrument (instrument_id, report_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
