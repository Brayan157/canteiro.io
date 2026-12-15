-- A solicitação imutável mantém a empresa, a assinatura e a data de corte.
CREATE TABLE subscription_termination (
    request_id UUID PRIMARY KEY REFERENCES subscription_service_request(id),
    recorded_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX ix_subscription_cancellation_due ON subscription_service_request(effective_on, seq)
    WHERE request_type='CANCEL';
CREATE TRIGGER trg_subscription_termination_immutable BEFORE UPDATE OR DELETE ON subscription_termination
    FOR EACH ROW EXECUTE FUNCTION prevent_subscription_service_mutation();
