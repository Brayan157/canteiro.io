CREATE TABLE employee_employment_term (
    company_id UUID NOT NULL,
    employee_id UUID NOT NULL,
    employment_id UUID NOT NULL,
    employment_version BIGINT NOT NULL CHECK (employment_version > 0),
    operation VARCHAR(20) NOT NULL CHECK (operation IN ('RECORD', 'EXTEND', 'MAKE_INDEFINITE')),
    contract_type VARCHAR(20) NOT NULL CHECK (contract_type IN ('INDEFINITE', 'FIXED_TERM', 'PROBATION')),
    planned_end_on DATE,
    recorded_by_user_id UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, employment_id, employment_version),
    FOREIGN KEY (employment_id, company_id, employee_id) REFERENCES employee_employment (id, company_id, employee_id),
    FOREIGN KEY (recorded_by_user_id, company_id) REFERENCES company_user (user_id, company_id),
    CHECK (contract_type <> 'INDEFINITE' OR planned_end_on IS NULL),
    CHECK (contract_type <> 'PROBATION' OR planned_end_on IS NOT NULL)
);

INSERT INTO permission (id, module, action, active) VALUES
    ('00000000-0000-0000-0000-000000011051', 'EMPLOYEES', 'VIEW_EMPLOYMENT_TERMS', TRUE),
    ('00000000-0000-0000-0000-000000011052', 'EMPLOYEES', 'MANAGE_EMPLOYMENT_TERMS', TRUE)
ON CONFLICT (module, action) DO NOTHING;
