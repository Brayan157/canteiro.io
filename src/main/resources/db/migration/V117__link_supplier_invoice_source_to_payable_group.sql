CREATE TABLE payable_supplier_invoice (
    financial_group_id uuid NOT NULL,
    company_id uuid NOT NULL,
    access_key varchar(44) NOT NULL CHECK (access_key ~ '^[0-9]{44}$'),
    invoice_number varchar(9) NOT NULL CHECK (invoice_number ~ '^[0-9]{1,9}$'),
    issued_on date NOT NULL,
    storage_key varchar(255) NOT NULL,
    source_sha256 varchar(64) NOT NULL CHECK (source_sha256 ~ '^[a-f0-9]{64}$'),
    size_bytes bigint NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    uploaded_at timestamptz NOT NULL,
    uploaded_by uuid NOT NULL,
    PRIMARY KEY (company_id, financial_group_id),
    UNIQUE (company_id, access_key),
    UNIQUE (storage_key),
    FOREIGN KEY (financial_group_id, company_id) REFERENCES payable_financial_group(id, company_id),
    FOREIGN KEY (uploaded_by, company_id) REFERENCES company_user(user_id, company_id)
);
