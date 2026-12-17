-- Reajuste de preço agendado pela plataforma para quem já assina.
-- O novo valor é o preço de tabela da mesma composição no dia do agendamento e só vale para
-- ciclos com vencimento a partir de effective_on, que respeita a garantia de 12 meses e 60 dias de aviso.
-- O registro nunca é apagado: o agendamento pode ser cancelado antes de valer, e os avisos
-- (e-mail, lembrete e confirmação de leitura na tela) ficam marcados na própria linha.
CREATE TABLE subscription_price_adjustment (
    id UUID PRIMARY KEY,
    seq BIGSERIAL UNIQUE NOT NULL,
    subscription_id UUID NOT NULL,
    company_id UUID NOT NULL,
    scheduled_by UUID NOT NULL REFERENCES app_user(id),
    scheduled_at TIMESTAMPTZ NOT NULL,
    billing_period VARCHAR(8) NOT NULL CHECK (billing_period IN ('MONTHLY', 'ANNUAL')),
    previous_amount NUMERIC(19, 2) NOT NULL CHECK (previous_amount > 0),
    new_monthly_amount NUMERIC(19, 2) NOT NULL CHECK (new_monthly_amount > 0),
    new_annual_amount NUMERIC(19, 2) CHECK (new_annual_amount IS NULL OR new_annual_amount > 0),
    effective_on DATE NOT NULL,
    notice_sent_at TIMESTAMPTZ,
    reminder_sent_at TIMESTAMPTZ,
    acknowledged_at TIMESTAMPTZ,
    acknowledged_by UUID REFERENCES app_user(id),
    cancelled_at TIMESTAMPTZ,
    cancelled_by UUID REFERENCES app_user(id),
    cancellation_reason VARCHAR(500),
    cancellation_notice_sent_at TIMESTAMPTZ,
    FOREIGN KEY (subscription_id, company_id) REFERENCES subscription(id, company_id),
    CONSTRAINT ck_price_adjustment_amount CHECK (
        (billing_period = 'MONTHLY' AND new_monthly_amount > previous_amount)
        OR (billing_period = 'ANNUAL' AND new_annual_amount IS NOT NULL AND new_annual_amount > previous_amount)
    ),
    CONSTRAINT ck_price_adjustment_notice CHECK (effective_on >= (scheduled_at AT TIME ZONE 'America/Sao_Paulo')::date + 60),
    CONSTRAINT ck_price_adjustment_ack CHECK ((acknowledged_at IS NULL) = (acknowledged_by IS NULL)),
    CONSTRAINT ck_price_adjustment_cancel CHECK (
        (cancelled_at IS NULL AND cancelled_by IS NULL AND cancellation_reason IS NULL AND cancellation_notice_sent_at IS NULL)
        OR (cancelled_at IS NOT NULL AND cancelled_by IS NOT NULL AND length(btrim(cancellation_reason)) > 0)
    )
);

CREATE INDEX ix_price_adjustment_subscription ON subscription_price_adjustment(company_id, subscription_id, effective_on DESC, seq DESC);
CREATE INDEX ix_price_adjustment_notices ON subscription_price_adjustment(effective_on) WHERE cancelled_at IS NULL;

-- Só os marcadores de aviso, leitura e cancelamento podem ser preenchidos, uma única vez cada.
CREATE FUNCTION prevent_price_adjustment_mutation() RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'Subscription price adjustment history is immutable';
    END IF;
    IF NEW.id IS DISTINCT FROM OLD.id OR NEW.seq IS DISTINCT FROM OLD.seq
        OR NEW.subscription_id IS DISTINCT FROM OLD.subscription_id OR NEW.company_id IS DISTINCT FROM OLD.company_id
        OR NEW.scheduled_by IS DISTINCT FROM OLD.scheduled_by OR NEW.scheduled_at IS DISTINCT FROM OLD.scheduled_at
        OR NEW.billing_period IS DISTINCT FROM OLD.billing_period OR NEW.previous_amount IS DISTINCT FROM OLD.previous_amount
        OR NEW.new_monthly_amount IS DISTINCT FROM OLD.new_monthly_amount
        OR NEW.new_annual_amount IS DISTINCT FROM OLD.new_annual_amount OR NEW.effective_on IS DISTINCT FROM OLD.effective_on
        OR (OLD.notice_sent_at IS NOT NULL AND NEW.notice_sent_at IS DISTINCT FROM OLD.notice_sent_at)
        OR (OLD.reminder_sent_at IS NOT NULL AND NEW.reminder_sent_at IS DISTINCT FROM OLD.reminder_sent_at)
        OR (OLD.acknowledged_at IS NOT NULL AND (NEW.acknowledged_at IS DISTINCT FROM OLD.acknowledged_at
            OR NEW.acknowledged_by IS DISTINCT FROM OLD.acknowledged_by))
        OR (OLD.cancelled_at IS NOT NULL AND (NEW.cancelled_at IS DISTINCT FROM OLD.cancelled_at
            OR NEW.cancelled_by IS DISTINCT FROM OLD.cancelled_by
            OR NEW.cancellation_reason IS DISTINCT FROM OLD.cancellation_reason))
        OR (OLD.cancellation_notice_sent_at IS NOT NULL
            AND NEW.cancellation_notice_sent_at IS DISTINCT FROM OLD.cancellation_notice_sent_at) THEN
        RAISE EXCEPTION 'Subscription price adjustment history is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_price_adjustment_immutable BEFORE UPDATE OR DELETE ON subscription_price_adjustment
    FOR EACH ROW EXECUTE FUNCTION prevent_price_adjustment_mutation();
