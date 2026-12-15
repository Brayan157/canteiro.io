CREATE TABLE subscription_service_request (
    id UUID PRIMARY KEY,
    seq BIGSERIAL UNIQUE NOT NULL,
    subscription_id UUID NOT NULL,
    company_id UUID NOT NULL,
    requested_by UUID NOT NULL,
    requested_at TIMESTAMPTZ NOT NULL,
    request_type VARCHAR(16) NOT NULL CHECK (request_type IN ('CANCEL', 'CHANGE_PLAN')),
    period_start DATE NOT NULL,
    period_end_exclusive DATE NOT NULL,
    effective_on DATE NOT NULL,
    plan_id UUID REFERENCES plan(id),
    bundle_id UUID REFERENCES plan_bundle(id),
    offer_name VARCHAR(100),
    plan_names TEXT[] NOT NULL,
    plan_ids UUID[] NOT NULL,
    feature_ids UUID[] NOT NULL,
    previous_amount NUMERIC(19,2) NOT NULL CHECK (previous_amount>=0),
    monthly_amount NUMERIC(19,2),
    prorated_amount NUMERIC(19,2) NOT NULL CHECK (prorated_amount>=0),
    charge_id UUID UNIQUE,
    FOREIGN KEY (subscription_id,company_id) REFERENCES subscription(id,company_id),
    FOREIGN KEY (requested_by,company_id) REFERENCES company_user(user_id,company_id),
    FOREIGN KEY (charge_id,company_id) REFERENCES platform_charge(id,company_id),
    CHECK (period_start < period_end_exclusive AND cardinality(plan_ids)=cardinality(plan_names)),
    CHECK ((prorated_amount=0 AND charge_id IS NULL) OR (prorated_amount>0 AND charge_id IS NOT NULL)),
    CHECK ((request_type='CANCEL' AND effective_on=period_end_exclusive AND plan_id IS NULL AND bundle_id IS NULL
            AND monthly_amount IS NULL AND prorated_amount=0 AND cardinality(plan_ids)=0)
        OR (request_type='CHANGE_PLAN' AND effective_on>=period_start AND effective_on<period_end_exclusive
            AND num_nonnulls(plan_id,bundle_id)=1 AND offer_name IS NOT NULL AND monthly_amount IS NOT NULL
            AND monthly_amount>previous_amount AND cardinality(plan_ids)>0))
);

CREATE UNIQUE INDEX uk_subscription_service_cancel ON subscription_service_request(subscription_id) WHERE request_type='CANCEL';
CREATE INDEX ix_subscription_service_history ON subscription_service_request(company_id,subscription_id,seq DESC);
CREATE FUNCTION prevent_subscription_service_mutation() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Subscription service history is immutable';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_subscription_service_immutable BEFORE UPDATE OR DELETE ON subscription_service_request
    FOR EACH ROW EXECUTE FUNCTION prevent_subscription_service_mutation();
