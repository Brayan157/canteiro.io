CREATE TABLE contract_document (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    contract_id UUID,
    work_id UUID,
    employment_id UUID,
    employment_version BIGINT,
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    sha256 VARCHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    created_by_user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    CHECK ((contract_id IS NOT NULL AND work_id IS NOT NULL AND employment_id IS NULL AND employment_version IS NULL)
        OR (contract_id IS NULL AND work_id IS NULL AND employment_id IS NOT NULL AND employment_version IS NOT NULL)),
    UNIQUE (company_id, contract_id),
    UNIQUE (company_id, employment_id, employment_version),
    FOREIGN KEY (contract_id, company_id, work_id) REFERENCES contract (id, company_id, work_id),
    FOREIGN KEY (company_id, employment_id, employment_version)
        REFERENCES employee_employment_term (company_id, employment_id, employment_version),
    FOREIGN KEY (created_by_user_id, company_id) REFERENCES company_user (user_id, company_id)
);

INSERT INTO permission (id, module, action, active) VALUES
    ('00000000-0000-0000-0000-000000011401', 'EMPLOYEES', 'VIEW_CONTRACT_DOCUMENT', TRUE),
    ('00000000-0000-0000-0000-000000011402', 'EMPLOYEES', 'MANAGE_CONTRACT_DOCUMENT', TRUE),
    ('00000000-0000-0000-0000-000000011403', 'CONTRACTS', 'VIEW_CONTRACT_DOCUMENT', TRUE),
    ('00000000-0000-0000-0000-000000011404', 'CONTRACTS', 'MANAGE_CONTRACT_DOCUMENT', TRUE);
