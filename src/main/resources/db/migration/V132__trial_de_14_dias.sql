-- O teste grátis passa de 30 para 14 dias. As assinaturas que já entraram em teste
-- com 30 dias continuam válidas; nenhuma data existente é alterada.
ALTER TABLE subscription
    DROP CONSTRAINT ck_subscription_trial_dates,
    ADD CONSTRAINT ck_subscription_trial_dates CHECK (
        (status = 'PENDING_ACTIVATION' AND trial_started_on IS NULL AND trial_ends_on IS NULL)
        OR (
            status IN ('TRIAL', 'AWAITING_PAYMENT')
            AND trial_started_on IS NOT NULL
            AND trial_ends_on - trial_started_on IN (14, 30)
        )
    );
