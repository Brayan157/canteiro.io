-- Cortesia: a plataforma libera o uso sem cobrança, sem prazo para acabar. Ela nunca vira cobrança sozinha:
-- só termina quando o dono da plataforma passa a empresa para pagante, com plano, valor e data combinados.
-- A passagem abre uma assinatura nova, ancorada na primeira cobrança; a anterior fica como histórico e
-- nunca mais é cobrada, então os meses de cortesia não geram fatura.

ALTER TABLE subscription ADD COLUMN from_courtesy BOOLEAN NOT NULL DEFAULT FALSE;

-- Na assinatura que nasce de uma cortesia, o período livre vai da passagem até a primeira cobrança combinada.
ALTER TABLE subscription
    DROP CONSTRAINT ck_subscription_trial_dates,
    ADD CONSTRAINT ck_subscription_trial_dates CHECK (
        (status = 'PENDING_ACTIVATION' AND trial_started_on IS NULL AND trial_ends_on IS NULL AND NOT from_courtesy)
        OR (
            status IN ('TRIAL', 'AWAITING_PAYMENT')
            AND trial_started_on IS NOT NULL
            AND trial_ends_on IS NOT NULL
            AND ((from_courtesy AND trial_ends_on > trial_started_on)
                OR (NOT from_courtesy AND trial_ends_on - trial_started_on IN (14, 30)))
        )
    );

CREATE FUNCTION prevent_subscription_from_courtesy_change() RETURNS TRIGGER AS $$
BEGIN
    IF NEW.from_courtesy IS DISTINCT FROM OLD.from_courtesy
        OR (OLD.from_courtesy AND (NEW.trial_started_on IS DISTINCT FROM OLD.trial_started_on
            OR NEW.trial_ends_on IS DISTINCT FROM OLD.trial_ends_on)) THEN
        RAISE EXCEPTION 'Subscription courtesy origin is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_subscription_from_courtesy_immutable BEFORE UPDATE ON subscription
    FOR EACH ROW EXECUTE FUNCTION prevent_subscription_from_courtesy_change();

CREATE TABLE subscription_courtesy (
    id UUID PRIMARY KEY,
    seq BIGSERIAL UNIQUE NOT NULL,
    subscription_id UUID NOT NULL UNIQUE,
    company_id UUID NOT NULL,
    reason VARCHAR(500) NOT NULL CHECK (length(btrim(reason)) > 0),
    granted_by UUID NOT NULL REFERENCES app_user(id),
    granted_at TIMESTAMPTZ NOT NULL,
    ended_by UUID REFERENCES app_user(id),
    ended_at TIMESTAMPTZ,
    converted_subscription_id UUID UNIQUE,
    offer_name VARCHAR(200),
    billing_period VARCHAR(8) CHECK (billing_period IN ('MONTHLY', 'ANNUAL')),
    monthly_amount NUMERIC(19, 2) CHECK (monthly_amount > 0),
    annual_amount NUMERIC(19, 2) CHECK (annual_amount > 0),
    first_charge_on DATE,
    notice_sent_at TIMESTAMPTZ,
    FOREIGN KEY (subscription_id, company_id) REFERENCES subscription(id, company_id),
    FOREIGN KEY (converted_subscription_id, company_id) REFERENCES subscription(id, company_id),
    CONSTRAINT ck_courtesy_conversion CHECK (
        (ended_at IS NULL AND ended_by IS NULL AND converted_subscription_id IS NULL AND offer_name IS NULL
            AND billing_period IS NULL AND monthly_amount IS NULL AND annual_amount IS NULL
            AND first_charge_on IS NULL AND notice_sent_at IS NULL)
        OR (ended_at IS NOT NULL AND ended_by IS NOT NULL AND converted_subscription_id IS NOT NULL
            AND converted_subscription_id <> subscription_id AND offer_name IS NOT NULL
            AND billing_period IS NOT NULL AND monthly_amount IS NOT NULL AND first_charge_on IS NOT NULL
            AND (billing_period = 'ANNUAL') = (annual_amount IS NOT NULL))
    )
);

CREATE UNIQUE INDEX ux_subscription_courtesy_active ON subscription_courtesy(company_id) WHERE ended_at IS NULL;
CREATE INDEX ix_subscription_courtesy_notice ON subscription_courtesy(seq) WHERE ended_at IS NOT NULL AND notice_sent_at IS NULL;

-- A concessão não muda; a passagem para pagante e o aviso são preenchidos uma única vez. Nada é apagado.
CREATE FUNCTION prevent_subscription_courtesy_mutation() RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Subscription courtesy history is immutable';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.seq IS DISTINCT FROM OLD.seq
        OR NEW.subscription_id IS DISTINCT FROM OLD.subscription_id OR NEW.company_id IS DISTINCT FROM OLD.company_id
        OR NEW.reason IS DISTINCT FROM OLD.reason OR NEW.granted_by IS DISTINCT FROM OLD.granted_by
        OR NEW.granted_at IS DISTINCT FROM OLD.granted_at
        OR (OLD.ended_at IS NOT NULL AND (NEW.ended_at IS DISTINCT FROM OLD.ended_at
            OR NEW.ended_by IS DISTINCT FROM OLD.ended_by
            OR NEW.converted_subscription_id IS DISTINCT FROM OLD.converted_subscription_id
            OR NEW.offer_name IS DISTINCT FROM OLD.offer_name
            OR NEW.billing_period IS DISTINCT FROM OLD.billing_period
            OR NEW.monthly_amount IS DISTINCT FROM OLD.monthly_amount
            OR NEW.annual_amount IS DISTINCT FROM OLD.annual_amount
            OR NEW.first_charge_on IS DISTINCT FROM OLD.first_charge_on))
        OR (OLD.notice_sent_at IS NOT NULL AND NEW.notice_sent_at IS DISTINCT FROM OLD.notice_sent_at) THEN
        RAISE EXCEPTION 'Subscription courtesy history is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_subscription_courtesy_immutable BEFORE UPDATE OR DELETE ON subscription_courtesy
    FOR EACH ROW EXECUTE FUNCTION prevent_subscription_courtesy_mutation();
