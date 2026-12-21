-- NULL means unlimited, preserving all legacy contracts.
ALTER TABLE plan ADD COLUMN user_limit integer CHECK (user_limit > 0);
ALTER TABLE subscription_item ADD COLUMN user_limit integer;
ALTER TABLE subscription_service_request ADD COLUMN user_limit integer;
ALTER TABLE subscription_courtesy ADD COLUMN custom_licenses boolean NOT NULL DEFAULT false,
    ADD COLUMN user_limit integer CHECK (user_limit > 0);

CREATE FUNCTION snapshot_license_limit() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE previous_ids uuid[]; previous_limit integer;
BEGIN
    IF TG_TABLE_NAME='subscription_item' THEN
        SELECT user_limit INTO NEW.user_limit FROM plan WHERE id=NEW.plan_id;
    ELSIF NEW.request_type IN ('CHANGE_PLAN','CHANGE_PERIOD') THEN
        IF NEW.request_type='CHANGE_PERIOD' THEN
            SELECT plan_ids,user_limit INTO previous_ids,previous_limit FROM subscription_service_request
            WHERE subscription_id=NEW.subscription_id AND request_type IN ('CHANGE_PLAN','CHANGE_PERIOD')
            ORDER BY seq DESC LIMIT 1;
            IF NOT FOUND THEN
                SELECT array_agg(plan_id), CASE WHEN count(*)=count(user_limit) THEN max(user_limit) END
                INTO previous_ids,previous_limit FROM subscription_item WHERE subscription_id=NEW.subscription_id;
            END IF;
            IF previous_ids @> NEW.plan_ids AND previous_ids <@ NEW.plan_ids THEN
                NEW.user_limit := previous_limit;
                RETURN NEW;
            END IF;
        END IF;
        SELECT CASE WHEN count(*)=count(user_limit) THEN max(user_limit) END
          INTO NEW.user_limit FROM plan WHERE id=ANY(NEW.plan_ids);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER item_license_snapshot BEFORE INSERT ON subscription_item
    FOR EACH ROW EXECUTE FUNCTION snapshot_license_limit();
CREATE TRIGGER upgrade_license_snapshot BEFORE INSERT ON subscription_service_request
    FOR EACH ROW EXECUTE FUNCTION snapshot_license_limit();

CREATE VIEW company_licenses AS
SELECT s.company_id, s.id subscription_id, c.id courtesy_id,
       coalesce(c.custom_licenses,false) customized,
       CASE WHEN c.custom_licenses THEN c.user_limit
            WHEN r.seq IS NOT NULL THEN r.user_limit ELSE i.user_limit END user_limit,
       u.used_users
FROM (SELECT DISTINCT ON (company_id) company_id,id FROM subscription
      ORDER BY company_id,created_at DESC,id) s
LEFT JOIN subscription_courtesy c ON c.subscription_id=s.id AND c.ended_at IS NULL
LEFT JOIN LATERAL (SELECT seq,user_limit FROM subscription_service_request
    WHERE subscription_id=s.id AND request_type IN ('CHANGE_PLAN','CHANGE_PERIOD')
    AND effective_on <= (now() AT TIME ZONE 'America/Sao_Paulo')::date ORDER BY seq DESC LIMIT 1) r ON true
LEFT JOIN LATERAL (SELECT CASE WHEN count(*)=count(user_limit) THEN max(user_limit) END user_limit
    FROM subscription_item WHERE subscription_id=s.id) i ON true
LEFT JOIN LATERAL (SELECT count(*) used_users FROM company_user cu JOIN app_user a ON a.id=cu.user_id
    WHERE cu.company_id=s.company_id AND a.status<>'INACTIVE') u ON true;

CREATE FUNCTION enforce_company_licenses() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE tenant uuid;
BEGIN
    IF TG_TABLE_NAME='company_user' THEN
        tenant := NEW.company_id;
    ELSE
        SELECT company_id INTO tenant FROM company_user WHERE user_id=NEW.id;
    END IF;
    IF tenant IS NOT NULL THEN
        PERFORM 1 FROM company WHERE id=tenant FOR NO KEY UPDATE;
        IF EXISTS (SELECT FROM company_licenses WHERE company_id=tenant AND used_users>user_limit) THEN
            RAISE EXCEPTION 'company_user_license_limit' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER enforce_invitation_license AFTER INSERT ON company_user
    FOR EACH ROW EXECUTE FUNCTION enforce_company_licenses();
CREATE TRIGGER enforce_reactivation_license AFTER UPDATE OF status ON app_user
    FOR EACH ROW WHEN (OLD.status='INACTIVE' AND NEW.status<>'INACTIVE')
    EXECUTE FUNCTION enforce_company_licenses();
