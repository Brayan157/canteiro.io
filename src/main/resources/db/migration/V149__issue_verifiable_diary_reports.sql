INSERT INTO permission (id, module, action, active)
VALUES ('00000000-0000-0000-0000-000000014901', 'WORK_DIARY', 'EXPORT', TRUE)
ON CONFLICT (module, action) DO NOTHING;

-- Relatório emitido: os nomes são os do momento da emissão e o sha256 é o do arquivo entregue.
CREATE TABLE work_diary_report (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    work_id UUID NOT NULL,
    code VARCHAR(20) NOT NULL UNIQUE CHECK (code ~ '^[0-9A-HJKMNP-TV-Z]{20}$'),
    company_name VARCHAR(255) NOT NULL,
    work_name VARCHAR(255) NOT NULL,
    from_date DATE NOT NULL,
    through_date DATE NOT NULL,
    filtered BOOLEAN NOT NULL,
    size_bytes INTEGER NOT NULL CHECK (size_bytes > 0),
    sha256 CHAR(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    issued_by UUID NOT NULL,
    issued_at TIMESTAMPTZ NOT NULL,
    CHECK (through_date >= from_date),
    FOREIGN KEY (work_id, company_id) REFERENCES obra (id, company_id),
    FOREIGN KEY (issued_by, company_id) REFERENCES company_user (user_id, company_id)
);

CREATE INDEX ix_work_diary_report_work ON work_diary_report (company_id, work_id, issued_at DESC, id);

CREATE TRIGGER trg_work_diary_report_immutable BEFORE UPDATE OR DELETE ON work_diary_report FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_work_diary_history_mutation();
