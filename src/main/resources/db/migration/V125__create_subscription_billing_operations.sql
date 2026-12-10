-- Cobrança dos assinantes: cliente no gateway, link de pagamento da fatura e pagamento registrado fora do gateway.
CREATE TABLE platform_gateway_customer (
    company_id UUID NOT NULL REFERENCES company (id),
    provider VARCHAR(30) NOT NULL,
    external_customer_id VARCHAR(100) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_platform_gateway_customer PRIMARY KEY (company_id, provider),
    CONSTRAINT uk_platform_gateway_customer_external UNIQUE (provider, external_customer_id),
    CONSTRAINT ck_platform_gateway_customer_external CHECK (LENGTH(BTRIM(external_customer_id)) > 0)
);

CREATE TABLE platform_charge_payment_link (
    charge_id UUID PRIMARY KEY REFERENCES platform_charge (id),
    payment_url VARCHAR(500) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_platform_charge_payment_link_https CHECK (payment_url ~ '^https://[^\s]+$')
);

CREATE TABLE platform_charge_manual_payment (
    id UUID PRIMARY KEY,
    charge_id UUID NOT NULL,
    company_id UUID NOT NULL,
    received_on DATE NOT NULL,
    amount NUMERIC(19, 2) NOT NULL,
    payment_method VARCHAR(30) NOT NULL,
    note VARCHAR(500),
    proof_filename VARCHAR(200),
    proof_content_type VARCHAR(50),
    proof_size INTEGER,
    proof_sha256 CHAR(64),
    proof_storage_key VARCHAR(600) UNIQUE,
    recorded_by_user_id UUID NOT NULL REFERENCES app_user (id),
    gateway_synced BOOLEAN NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_platform_charge_manual_payment_charge UNIQUE (charge_id),
    CONSTRAINT fk_platform_charge_manual_payment_charge FOREIGN KEY (charge_id, company_id) REFERENCES platform_charge (id, company_id),
    CONSTRAINT ck_platform_charge_manual_payment_amount CHECK (amount > 0),
    CONSTRAINT ck_platform_charge_manual_payment_method CHECK (payment_method IN ('PIX', 'BANK_TRANSFER', 'BANK_SLIP', 'CASH', 'CHECK', 'OTHER')),
    CONSTRAINT ck_platform_charge_manual_payment_note CHECK (note IS NULL OR LENGTH(BTRIM(note)) > 0),
    CONSTRAINT ck_platform_charge_manual_payment_proof CHECK (
        (proof_storage_key IS NULL AND proof_filename IS NULL AND proof_content_type IS NULL AND proof_size IS NULL AND proof_sha256 IS NULL)
        OR (proof_storage_key IS NOT NULL AND proof_filename IS NOT NULL AND proof_content_type IN ('application/pdf', 'image/jpeg', 'image/png')
            AND proof_size BETWEEN 1 AND 10485760 AND proof_sha256 IS NOT NULL)
    )
);
CREATE INDEX ix_platform_charge_manual_payment_company ON platform_charge_manual_payment (company_id, received_on);

-- Um recebimento registrado à mão não pode ser apagado nem reescrito.
CREATE OR REPLACE FUNCTION prevent_platform_manual_payment_change() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'platform_charge_manual_payment is immutable';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_platform_charge_manual_payment_immutable BEFORE UPDATE OR DELETE ON platform_charge_manual_payment
    FOR EACH ROW EXECUTE FUNCTION prevent_platform_manual_payment_change();
