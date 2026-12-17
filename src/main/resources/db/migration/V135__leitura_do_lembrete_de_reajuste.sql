-- Leitura do lembrete do reajuste: nos 7 dias antes da data a janela volta para o dono da empresa,
-- mesmo que ele já tenha confirmado o primeiro aviso. A segunda confirmação fica registrada (quando e quem),
-- uma vez só, como a primeira.
ALTER TABLE subscription_price_adjustment
    ADD COLUMN reminder_acknowledged_at TIMESTAMPTZ,
    ADD COLUMN reminder_acknowledged_by UUID REFERENCES app_user(id),
    ADD CONSTRAINT ck_price_adjustment_reminder_ack CHECK ((reminder_acknowledged_at IS NULL) = (reminder_acknowledged_by IS NULL));

CREATE OR REPLACE FUNCTION prevent_price_adjustment_mutation() RETURNS TRIGGER AS $$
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
        OR (OLD.reminder_acknowledged_at IS NOT NULL AND (NEW.reminder_acknowledged_at IS DISTINCT FROM OLD.reminder_acknowledged_at
            OR NEW.reminder_acknowledged_by IS DISTINCT FROM OLD.reminder_acknowledged_by))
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
