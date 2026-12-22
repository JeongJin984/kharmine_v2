ALTER TABLE portfolio
    ADD CONSTRAINT fk_portfolio_current_snapshot FOREIGN KEY (current_snapshot_id)
        REFERENCES portfolio_snapshot (id);
