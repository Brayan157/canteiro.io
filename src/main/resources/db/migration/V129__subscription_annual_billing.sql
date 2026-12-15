-- Plano anual: preço anual opcional no catálogo e troca de periodicidade agendada pelo assinante.
-- Sem preço anual, o plano ou pacote não é oferecido no anual.
ALTER TABLE plan_price ADD COLUMN annual_amount NUMERIC(19, 2)
    CONSTRAINT ck_plan_price_annual_amount_positive CHECK (annual_amount IS NULL OR annual_amount > 0);
ALTER TABLE plan_bundle_price ADD COLUMN annual_amount NUMERIC(19, 2)
    CONSTRAINT ck_plan_bundle_price_annual_amount_positive CHECK (annual_amount IS NULL OR annual_amount > 0);

-- CHANGE_PERIOD começa sempre no fim do período em curso (data exclusiva), sem proporcional e sem crédito.
-- O histórico continua imutável; as linhas anteriores ficam MONTHLY.
ALTER TABLE subscription_service_request
    ADD COLUMN billing_period VARCHAR(8) NOT NULL DEFAULT 'MONTHLY'
        CONSTRAINT ck_subscription_service_billing_period CHECK (billing_period IN ('MONTHLY', 'ANNUAL')),
    ADD COLUMN annual_amount NUMERIC(19, 2);

ALTER TABLE subscription_service_request DROP CONSTRAINT subscription_service_request_request_type_check;
ALTER TABLE subscription_service_request DROP CONSTRAINT subscription_service_request_check2;

ALTER TABLE subscription_service_request ADD CONSTRAINT ck_subscription_service_request_type
    CHECK (request_type IN ('CANCEL', 'CHANGE_PLAN', 'CHANGE_PERIOD'));

ALTER TABLE subscription_service_request ADD CONSTRAINT ck_subscription_service_request_shape CHECK (
    (request_type = 'CANCEL' AND effective_on = period_end_exclusive AND plan_id IS NULL AND bundle_id IS NULL
        AND monthly_amount IS NULL AND annual_amount IS NULL AND billing_period = 'MONTHLY'
        AND prorated_amount = 0 AND cardinality(plan_ids) = 0)
    OR (request_type = 'CHANGE_PLAN' AND effective_on >= period_start AND effective_on < period_end_exclusive
        AND num_nonnulls(plan_id, bundle_id) = 1 AND offer_name IS NOT NULL AND monthly_amount IS NOT NULL
        AND monthly_amount > previous_amount AND cardinality(plan_ids) > 0
        AND billing_period = 'MONTHLY' AND annual_amount IS NULL)
    OR (request_type = 'CHANGE_PERIOD' AND effective_on = period_end_exclusive
        AND num_nonnulls(plan_id, bundle_id) = 1 AND offer_name IS NOT NULL AND monthly_amount IS NOT NULL
        AND monthly_amount > 0 AND cardinality(plan_ids) > 0 AND prorated_amount = 0 AND charge_id IS NULL
        AND ((billing_period = 'ANNUAL' AND annual_amount > 0) OR (billing_period = 'MONTHLY' AND annual_amount IS NULL)))
);

CREATE INDEX ix_subscription_service_terms ON subscription_service_request(company_id, subscription_id, effective_on, seq DESC)
    WHERE request_type IN ('CHANGE_PLAN', 'CHANGE_PERIOD');
