-- Contas bancárias da empresa, conta de destino do recebimento e comprovantes anexados ao recebimento.
CREATE TABLE company_bank_account (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    label VARCHAR(80) NOT NULL,
    bank_name VARCHAR(80),
    branch VARCHAR(20),
    account_number VARCHAR(30),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deactivated_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_company_bank_account_id_company UNIQUE (id, company_id),
    CONSTRAINT ck_company_bank_account_label CHECK (LENGTH(BTRIM(label)) >= 2),
    CONSTRAINT ck_company_bank_account_deactivation CHECK ((active AND deactivated_at IS NULL) OR (NOT active AND deactivated_at IS NOT NULL))
);
CREATE UNIQUE INDEX uk_company_bank_account_active_label ON company_bank_account (company_id, LOWER(BTRIM(label))) WHERE active;

CREATE TABLE receivable_settlement_destination (
    settlement_id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    bank_account_id UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_settlement_destination_settlement FOREIGN KEY (settlement_id, company_id) REFERENCES receivable_settlement (id, company_id),
    CONSTRAINT fk_settlement_destination_account FOREIGN KEY (bank_account_id, company_id) REFERENCES company_bank_account (id, company_id)
);
CREATE INDEX ix_settlement_destination_account ON receivable_settlement_destination (company_id, bank_account_id);

CREATE TABLE receivable_settlement_attachment (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    settlement_id UUID NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    content_type VARCHAR(50) NOT NULL,
    content_size INTEGER NOT NULL,
    sha256 CHAR(64) NOT NULL,
    storage_key VARCHAR(600) NOT NULL UNIQUE,
    uploaded_by UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_settlement_attachment_settlement FOREIGN KEY (settlement_id, company_id) REFERENCES receivable_settlement (id, company_id),
    CONSTRAINT ck_settlement_attachment_type CHECK (content_type IN ('application/pdf', 'image/jpeg', 'image/png')),
    CONSTRAINT ck_settlement_attachment_size CHECK (content_size > 0 AND content_size <= 10485760)
);
CREATE INDEX ix_settlement_attachment_settlement ON receivable_settlement_attachment (company_id, settlement_id, created_at);
