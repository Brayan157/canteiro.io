CREATE TABLE employee_aso_attachment (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    employee_id UUID NOT NULL,
    record_id UUID NOT NULL UNIQUE,
    category VARCHAR(12) NOT NULL DEFAULT 'ASO' CHECK (category = 'ASO'),
    content_type VARCHAR(24) NOT NULL CHECK (content_type IN ('application/pdf', 'image/jpeg', 'image/png')),
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    status VARCHAR(16) NOT NULL CHECK (status IN ('QUARANTINED', 'AVAILABLE', 'REJECTED')),
    uploaded_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (record_id, company_id, employee_id, category)
        REFERENCES employee_compliance_record (id, company_id, employee_id, category)
);

INSERT INTO permission (id, module, action, active)
VALUES ('00000000-0000-0000-0000-000000011081', 'EMPLOYEES', 'VIEW_ASO_ATTACHMENT', TRUE)
ON CONFLICT (module, action) DO NOTHING;
