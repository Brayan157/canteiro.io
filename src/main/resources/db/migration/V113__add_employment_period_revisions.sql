ALTER TABLE employee_employment_term ADD COLUMN operation_id UUID;
CREATE UNIQUE INDEX ux_employment_term_operation
    ON employee_employment_term (company_id, employment_id, operation_id)
    WHERE operation_id IS NOT NULL;

CREATE TABLE employee_employment_period_revision (
    company_id UUID NOT NULL,
    employee_id UUID NOT NULL,
    employment_id UUID NOT NULL,
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('VACATION', 'NOTICE_PERIOD')),
    period_id UUID NOT NULL,
    version BIGINT NOT NULL CHECK (version > 0),
    operation VARCHAR(10) NOT NULL CHECK (operation IN ('CREATE', 'UPDATE', 'CANCEL')),
    started_on DATE NOT NULL,
    planned_end_on DATE NOT NULL,
    reason VARCHAR(500),
    recorded_by_user_id UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, employment_id, kind, period_id, version),
    FOREIGN KEY (employment_id, company_id, employee_id)
        REFERENCES employee_employment (id, company_id, employee_id),
    FOREIGN KEY (recorded_by_user_id, company_id) REFERENCES company_user (user_id, company_id),
    CHECK (planned_end_on >= started_on),
    CHECK ((operation = 'CREATE') = (version = 1)),
    CHECK (operation = 'CREATE' OR NULLIF(BTRIM(reason), '') IS NOT NULL)
);

CREATE VIEW employee_employment_period_current AS
SELECT DISTINCT ON (company_id, employment_id, kind, period_id) *
FROM employee_employment_period_revision
ORDER BY company_id, employment_id, kind, period_id, version DESC;

INSERT INTO permission (id, module, action, active)
SELECT CAST('00000000-0000-0000-0000-' || LPAD((11300 + ROW_NUMBER() OVER (ORDER BY module, action))::text, 12, '0')
            AS UUID), module, action, TRUE
FROM (VALUES ('VACATIONS'), ('NOTICE_PERIODS')) AS modules(module)
CROSS JOIN (VALUES ('READ'), ('CREATE_DIRECT'), ('UPDATE_DIRECT'), ('CANCEL_DIRECT'),
                   ('REQUEST_CREATE'), ('REQUEST_UPDATE'), ('REQUEST_CANCEL'), ('APPROVE'), ('REJECT')) AS actions(action);
