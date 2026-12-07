CREATE TABLE employee_training_certificate (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    employee_id UUID NOT NULL,
    record_id UUID NOT NULL UNIQUE,
    category VARCHAR(12) NOT NULL DEFAULT 'TRAINING' CHECK (category = 'TRAINING'),
    content_type VARCHAR(24) NOT NULL CHECK (content_type = 'application/pdf'),
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    status VARCHAR(16) NOT NULL CHECK (status IN ('QUARANTINED', 'AVAILABLE', 'REJECTED')),
    uploaded_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (record_id, company_id, employee_id, category)
        REFERENCES employee_compliance_record (id, company_id, employee_id, category)
);

INSERT INTO permission (id, module, action, active)
VALUES ('00000000-0000-0000-0000-000000011111', 'EMPLOYEES', 'VIEW_TRAINING_CERTIFICATE', TRUE)
ON CONFLICT (module, action) DO NOTHING;
