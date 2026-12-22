ALTER TABLE portfolio
    ADD CONSTRAINT fk_portfolio_current_plan FOREIGN KEY (current_plan_version_id)
        REFERENCES portfolio_plan_version (id);
