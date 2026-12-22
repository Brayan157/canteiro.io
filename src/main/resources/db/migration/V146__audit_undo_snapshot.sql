-- Valores antes e depois de uma alteração de cadastro, cifrados, para o Desfazer da auditoria.
-- A auditoria continua imutável; esta tabela é temporária e perde a linha no fim do prazo.
CREATE TABLE audit_undo_snapshot (
    audit_event_id UUID PRIMARY KEY REFERENCES audit_event (id),
    company_id UUID NOT NULL REFERENCES company (id),
    entity_type VARCHAR(100) NOT NULL,
    entity_id UUID NOT NULL,
    before_state TEXT NOT NULL,
    after_state TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    change_request_id UUID REFERENCES change_request (id),
    request_state TEXT,
    undone_by_event_id UUID REFERENCES audit_event (id),
    CHECK (expires_at > created_at),
    CHECK ((change_request_id IS NULL) = (request_state IS NULL))
);

CREATE INDEX ix_audit_undo_snapshot_expires ON audit_undo_snapshot (expires_at);
CREATE INDEX ix_audit_undo_snapshot_company ON audit_undo_snapshot (company_id);
CREATE UNIQUE INDEX ux_audit_undo_snapshot_request ON audit_undo_snapshot (change_request_id) WHERE change_request_id IS NOT NULL;
