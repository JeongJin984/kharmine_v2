-- 거래 원장 항목 (DB 5장). 내용은 리비전에 있고, 여기는 최신 리비전과 삭제 여부만 가리킨다.
CREATE TABLE ledger_entry (
    id BINARY(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    version INT NOT NULL,
    owner_user_id BINARY(16) NOT NULL,
    account_id BINARY(16) NOT NULL,
    current_revision_id BINARY(16) NULL,
    deleted BOOLEAN NOT NULL,
    CONSTRAINT pk_ledger_entry PRIMARY KEY (id),
    CONSTRAINT fk_ledger_entry_account_owner FOREIGN KEY (account_id, owner_user_id)
        REFERENCES asset_account (id, owner_user_id),
    INDEX ix_ledger_entry_account_deleted (account_id, deleted),
    INDEX ix_ledger_entry_owner (owner_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
