-- 거래 리비전 (DB 5장). 불변: 정정·삭제는 새 리비전을 추가한다 (INV-05, INV-08).
CREATE TABLE ledger_entry_revision (
    id BINARY(16) NOT NULL,
    entry_id BINARY(16) NOT NULL,
    revision_no INT NOT NULL,
    entry_type VARCHAR(32) NOT NULL,
    trade_date DATE NOT NULL,
    instrument_id BINARY(16) NULL,
    currency CHAR(3) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    quantity DECIMAL(28,10) NULL,
    unit_price DECIMAL(28,10) NULL,
    fee_amount DECIMAL(28,10) NULL,
    tax_amount DECIMAL(28,10) NULL,
    cash_amount DECIMAL(28,10) NULL,
    affects_cash BOOLEAN NOT NULL,
    adjustment_target DECIMAL(28,10) NULL,
    note VARCHAR(200) NULL,
    created_by BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    CONSTRAINT pk_ledger_entry_revision PRIMARY KEY (id),
    CONSTRAINT uq_ledger_entry_revision_no UNIQUE (entry_id, revision_no),
    CONSTRAINT fk_ledger_entry_revision_entry FOREIGN KEY (entry_id) REFERENCES ledger_entry (id),
    CONSTRAINT fk_ledger_entry_revision_instrument FOREIGN KEY (instrument_id) REFERENCES instrument (id),
    CONSTRAINT ck_ledger_entry_revision_type CHECK (entry_type IN
        ('OPENING_POSITION', 'BUY', 'SELL', 'CASH_IN', 'CASH_OUT', 'DIVIDEND', 'FEE', 'TAX', 'ADJUSTMENT')),
    INDEX ix_ledger_entry_revision_list (trade_date, created_at, entry_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
