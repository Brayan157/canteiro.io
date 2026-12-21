ALTER TABLE subscription_service_request DROP CONSTRAINT ck_subscription_service_request_shape;
ALTER TABLE subscription_service_request ADD CONSTRAINT ck_subscription_service_request_shape CHECK (
    (request_type = 'CANCEL' AND effective_on = period_end_exclusive AND plan_id IS NULL AND bundle_id IS NULL
        AND monthly_amount IS NULL AND annual_amount IS NULL AND billing_period = 'MONTHLY'
        AND prorated_amount = 0 AND cardinality(plan_ids) = 0)
    OR (request_type = 'CHANGE_PLAN' AND effective_on >= period_start AND effective_on < period_end_exclusive
        AND num_nonnulls(plan_id, bundle_id) = 1 AND offer_name IS NOT NULL AND monthly_amount IS NOT NULL
        AND monthly_amount > previous_amount AND cardinality(plan_ids) > 0
        AND ((billing_period = 'MONTHLY' AND annual_amount IS NULL)
            OR (billing_period = 'ANNUAL' AND annual_amount IS NOT NULL AND annual_amount > 0)))
    OR (request_type = 'CHANGE_PERIOD' AND effective_on = period_end_exclusive
        AND num_nonnulls(plan_id, bundle_id) = 1 AND offer_name IS NOT NULL AND monthly_amount IS NOT NULL
        AND monthly_amount > 0 AND cardinality(plan_ids) > 0 AND prorated_amount = 0 AND charge_id IS NULL
        AND ((billing_period = 'ANNUAL' AND annual_amount > 0) OR (billing_period = 'MONTHLY' AND annual_amount IS NULL)))
);
