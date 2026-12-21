-- NULL preserva o mensal inicial. Conversões de cortesia mantêm o acordo próprio.
ALTER TABLE subscription ADD COLUMN initial_annual_amount NUMERIC(19, 2),
    ADD CONSTRAINT ck_initial_annual_amount CHECK (
        initial_annual_amount IS NULL OR (initial_annual_amount > 0 AND NOT from_courtesy)
    );
