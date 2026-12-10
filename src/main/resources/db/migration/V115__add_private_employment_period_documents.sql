CREATE TABLE employment_period_document (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    employment_id UUID NOT NULL,
    kind VARCHAR(20) NOT NULL,
    period_id UUID NOT NULL,
    version BIGINT NOT NULL,
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    sha256 VARCHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    created_by_user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (company_id, employment_id, kind, period_id, version),
    FOREIGN KEY (company_id, employment_id, kind, period_id, version)
        REFERENCES employee_employment_period_revision (company_id, employment_id, kind, period_id, version),
    FOREIGN KEY (created_by_user_id, company_id) REFERENCES company_user (user_id, company_id)
);

INSERT INTO permission (id, module, action, active) VALUES
    ('00000000-0000-0000-0000-000000011501', 'VACATIONS', 'VIEW_PERIOD_DOCUMENT', TRUE),
    ('00000000-0000-0000-0000-000000011502', 'VACATIONS', 'MANAGE_PERIOD_DOCUMENT', TRUE),
    ('00000000-0000-0000-0000-000000011503', 'NOTICE_PERIODS', 'VIEW_PERIOD_DOCUMENT', TRUE),
    ('00000000-0000-0000-0000-000000011504', 'NOTICE_PERIODS', 'MANAGE_PERIOD_DOCUMENT', TRUE);
