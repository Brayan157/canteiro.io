CREATE TABLE employee_compliance_record (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    employee_id UUID NOT NULL,
    category VARCHAR(12) NOT NULL CHECK (category IN ('TRAINING', 'ASO')),
    title VARCHAR(160),
    issuer VARCHAR(160),
    exam_type VARCHAR(32) CHECK (exam_type IN ('ADMISSIONAL', 'PERIODIC', 'RETURN_TO_WORK', 'RISK_CHANGE', 'DISMISSAL')),
    recorded_on DATE NOT NULL,
    valid_until DATE,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    inactive_at TIMESTAMPTZ,
    UNIQUE (id, company_id, employee_id, category),
    FOREIGN KEY (employee_id, company_id) REFERENCES employee (id, company_id),
    CHECK (valid_until IS NULL OR valid_until >= recorded_on),
    CHECK ((category = 'TRAINING' AND title IS NOT NULL AND exam_type IS NULL)
        OR (category = 'ASO' AND title IS NULL AND issuer IS NULL AND exam_type IS NOT NULL))
);

CREATE INDEX ix_employee_compliance_history
    ON employee_compliance_record (company_id, employee_id, category, recorded_on DESC, id DESC);

INSERT INTO permission (id, module, action, active) VALUES
    ('00000000-0000-0000-0000-000000011061', 'EMPLOYEES', 'VIEW_TRAINING_RECORDS', TRUE),
    ('00000000-0000-0000-0000-000000011062', 'EMPLOYEES', 'MANAGE_TRAINING_RECORDS', TRUE),
    ('00000000-0000-0000-0000-000000011063', 'EMPLOYEES', 'VIEW_OCCUPATIONAL_HEALTH', TRUE),
    ('00000000-0000-0000-0000-000000011064', 'EMPLOYEES', 'MANAGE_OCCUPATIONAL_HEALTH', TRUE)
ON CONFLICT (module, action) DO NOTHING;
