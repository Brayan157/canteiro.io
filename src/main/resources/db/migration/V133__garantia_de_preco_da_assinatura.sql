-- O preço contratado fica garantido por 12 meses a partir da primeira mensalidade,
-- que vence no fim do teste grátis. A data é gravada quando o teste começa e não muda depois:
-- um reajuste futuro só pode valer a partir do dia seguinte a ela.
ALTER TABLE subscription ADD COLUMN price_guaranteed_until DATE;

-- Assinaturas que já começaram o teste recebem a mesma regra; o preço delas não é alterado.
UPDATE subscription
SET price_guaranteed_until = (trial_ends_on + INTERVAL '12 months' - INTERVAL '1 day')::date
WHERE trial_ends_on IS NOT NULL;

ALTER TABLE subscription
    ADD CONSTRAINT ck_subscription_price_guarantee CHECK (
        (status = 'PENDING_ACTIVATION' AND price_guaranteed_until IS NULL)
        OR (status <> 'PENDING_ACTIVATION' AND price_guaranteed_until > trial_ends_on)
    );

CREATE FUNCTION prevent_subscription_price_guarantee_change()
RETURNS TRIGGER AS $$
BEGIN
    IF OLD.price_guaranteed_until IS NOT NULL
        AND NEW.price_guaranteed_until IS DISTINCT FROM OLD.price_guaranteed_until THEN
        RAISE EXCEPTION 'Subscription price guarantee is immutable';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_subscription_price_guarantee_immutable
    BEFORE UPDATE ON subscription
    FOR EACH ROW
    EXECUTE FUNCTION prevent_subscription_price_guarantee_change();
