CREATE TABLE employee_occupational_exam_attachment (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    employee_id UUID NOT NULL,
    record_id UUID NOT NULL UNIQUE,
    category VARCHAR(12) NOT NULL DEFAULT 'EXAM' CHECK (category = 'EXAM'),
    content_type VARCHAR(24) NOT NULL CHECK (content_type = 'application/pdf'),
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    status VARCHAR(16) NOT NULL CHECK (status IN ('QUARANTINED', 'AVAILABLE', 'REJECTED')),
    uploaded_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (record_id, company_id, employee_id, category)
        REFERENCES employee_compliance_record (id, company_id, employee_id, category)
);

INSERT INTO permission (id, module, action, active)
VALUES ('00000000-0000-0000-0000-000000011121', 'EMPLOYEES', 'VIEW_OCCUPATIONAL_EXAM_ATTACHMENT', TRUE)
ON CONFLICT (module, action) DO NOTHING;
