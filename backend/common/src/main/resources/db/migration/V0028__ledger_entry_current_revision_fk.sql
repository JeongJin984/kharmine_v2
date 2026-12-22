-- ledger_entry.current_revision_id → 리비전. 두 테이블이 서로를 가리키므로 따로 건다.
ALTER TABLE ledger_entry
    ADD CONSTRAINT fk_ledger_entry_current_revision FOREIGN KEY (current_revision_id)
        REFERENCES ledger_entry_revision (id);
