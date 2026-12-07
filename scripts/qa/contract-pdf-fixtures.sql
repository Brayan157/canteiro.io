-- Run only in the isolated contract PDF QA database created by start-contract-pdf.ps1.
BEGIN;
CREATE EXTENSION IF NOT EXISTS pgcrypto;
INSERT INTO company (id, corporate_name, document, email)
VALUES ('79000000-0000-0000-0000-000000000001', 'QA de contratos', '10000000000001', 'qa-company@example.test')
ON CONFLICT DO NOTHING;
INSERT INTO app_user (id, email, user_type, status, password_hash, password_changed_at)
VALUES ('79000000-0000-0000-0000-000000000002', 'qa-contratos@example.test', 'COMPANY', 'ACTIVE',
    crypt(:'qa_password', gen_salt('bf', 12)), CURRENT_TIMESTAMP)
ON CONFLICT DO NOTHING;
INSERT INTO company_user (id, company_id, user_id)
VALUES ('79000000-0000-0000-0000-000000000003', '79000000-0000-0000-0000-000000000001', '79000000-0000-0000-0000-000000000002')
ON CONFLICT DO NOTHING;
INSERT INTO access_role (id, company_id, name)
VALUES ('79000000-0000-0000-0000-000000000004', '79000000-0000-0000-0000-000000000001', 'RH e contratos QA')
ON CONFLICT DO NOTHING;
INSERT INTO user_role (id, user_id, role_id, company_id)
VALUES ('79000000-0000-0000-0000-000000000005', '79000000-0000-0000-0000-000000000002',
    '79000000-0000-0000-0000-000000000004', '79000000-0000-0000-0000-000000000001')
ON CONFLICT DO NOTHING;
INSERT INTO role_permission (id, role_id, permission_id)
SELECT gen_random_uuid(), '79000000-0000-0000-0000-000000000004', id FROM permission
WHERE active AND (
    (module = 'EMPLOYEES' AND action IN ('READ', 'VIEW_EMPLOYMENT_TERMS', 'MANAGE_EMPLOYMENT_TERMS',
        'VIEW_CONTRACT_DOCUMENT', 'MANAGE_CONTRACT_DOCUMENT'))
    OR (module IN ('WORKS', 'CUSTOMERS', 'SERVICES') AND action = 'READ')
    OR (module = 'CONTRACTS' AND action IN ('READ', 'UPDATE_DIRECT', 'VIEW_CONTRACT_DOCUMENT', 'MANAGE_CONTRACT_DOCUMENT'))
)
ON CONFLICT DO NOTHING;
INSERT INTO employee (id, company_id, full_name, job_title, registration_number, document_type,
    document_number, birth_date, employment_type, employment_start_date, gender, compensation_frequency, compensation_amount)
VALUES ('79000000-0000-0000-0000-000000000006', '79000000-0000-0000-0000-000000000001',
    'Funcionário QA', 'Técnico de obra', 'QA-001', 'OTHER', 'QAIDENTIDADE001', DATE '1990-01-15',
    'EMPLOYEE', DATE '2026-12-01', 'PREFER_NOT_TO_INFORM', 'MONTHLY', 3000.00),
    ('79000000-0000-0000-0000-000000000012', '79000000-0000-0000-0000-000000000001',
    'Funcionário QA para enviar PDF', 'Assistente de obra', 'QA-002', 'OTHER', 'QAIDENTIDADE002', DATE '1992-02-15',
    'EMPLOYEE', DATE '2026-12-01', 'PREFER_NOT_TO_INFORM', 'MONTHLY', 3000.00)
ON CONFLICT (id) DO UPDATE SET
    job_title = COALESCE(NULLIF(BTRIM(employee.job_title), ''), EXCLUDED.job_title),
    registration_number = COALESCE(employee.registration_number, EXCLUDED.registration_number),
    document_type = COALESCE(employee.document_type, EXCLUDED.document_type),
    document_number = COALESCE(employee.document_number, EXCLUDED.document_number),
    birth_date = COALESCE(employee.birth_date, EXCLUDED.birth_date),
    employment_type = COALESCE(employee.employment_type, EXCLUDED.employment_type),
    employment_start_date = COALESCE(employee.employment_start_date, EXCLUDED.employment_start_date),
    gender = COALESCE(employee.gender, EXCLUDED.gender),
    compensation_frequency = COALESCE(employee.compensation_frequency, EXCLUDED.compensation_frequency),
    compensation_amount = COALESCE(employee.compensation_amount, EXCLUDED.compensation_amount)
WHERE employee.company_id = EXCLUDED.company_id;
INSERT INTO employee_employment (id, company_id, employee_id, started_on, version, recorded_by_user_id, recorded_at)
VALUES ('79000000-0000-0000-0000-000000000007', '79000000-0000-0000-0000-000000000001',
    '79000000-0000-0000-0000-000000000006', DATE '2026-12-01', 1, '79000000-0000-0000-0000-000000000002', NOW())
ON CONFLICT DO NOTHING;
INSERT INTO employee_employment_term (company_id, employee_id, employment_id, employment_version,
    operation, contract_type, planned_end_on, recorded_by_user_id, recorded_at)
VALUES ('79000000-0000-0000-0000-000000000001', '79000000-0000-0000-0000-000000000006',
    '79000000-0000-0000-0000-000000000007', 1, 'RECORD', 'FIXED_TERM', DATE '2027-02-28',
    '79000000-0000-0000-0000-000000000002', NOW())
ON CONFLICT DO NOTHING;
INSERT INTO final_customer (id, company_id, customer_type, name, document)
VALUES ('79000000-0000-0000-0000-000000000008', '79000000-0000-0000-0000-000000000001', 'LEGAL', 'Cliente QA', '10000000000002')
ON CONFLICT DO NOTHING;
INSERT INTO obra (id, company_id, final_customer_id, name, status, execution_location_type)
VALUES ('79000000-0000-0000-0000-000000000009', '79000000-0000-0000-0000-000000000001',
    '79000000-0000-0000-0000-000000000008', 'Obra QA', 'ACTIVE', 'FINAL_CUSTOMER_LOCATION')
ON CONFLICT DO NOTHING;
INSERT INTO contract (id, company_id, work_id, name, status, currency)
VALUES ('79000000-0000-0000-0000-000000000010', '79000000-0000-0000-0000-000000000001',
    '79000000-0000-0000-0000-000000000009', 'Contrato comercial QA', 'ACTIVE', 'BRL'),
    ('79000000-0000-0000-0000-000000000011', '79000000-0000-0000-0000-000000000001',
    '79000000-0000-0000-0000-000000000009', 'Contrato QA para enviar PDF', 'ACTIVE', 'BRL')
ON CONFLICT DO NOTHING;
INSERT INTO contract (id, company_id, work_id, name, status, currency)
SELECT '79000000-0000-0000-0000-000000000014', '79000000-0000-0000-0000-000000000001',
    '79000000-0000-0000-0000-000000000009', 'Contrato QA para novo envio', 'ACTIVE', 'BRL'
WHERE EXISTS (
    SELECT 1 FROM contract_document WHERE company_id = '79000000-0000-0000-0000-000000000001'
        AND contract_id = '79000000-0000-0000-0000-000000000011'
)
ON CONFLICT DO NOTHING;
INSERT INTO employee_employment (id, company_id, employee_id, started_on, version, recorded_by_user_id, recorded_at)
VALUES ('79000000-0000-0000-0000-000000000013', '79000000-0000-0000-0000-000000000001',
    '79000000-0000-0000-0000-000000000012', DATE '2026-12-01', 1, '79000000-0000-0000-0000-000000000002', NOW())
ON CONFLICT DO NOTHING;
INSERT INTO employee_employment_term (company_id, employee_id, employment_id, employment_version,
    operation, contract_type, recorded_by_user_id, recorded_at)
VALUES ('79000000-0000-0000-0000-000000000001', '79000000-0000-0000-0000-000000000012',
    '79000000-0000-0000-0000-000000000013', 1, 'RECORD', 'INDEFINITE',
    '79000000-0000-0000-0000-000000000002', NOW())
ON CONFLICT DO NOTHING;
COMMIT;
