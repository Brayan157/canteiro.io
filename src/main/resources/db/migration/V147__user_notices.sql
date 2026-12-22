-- Avisos por pessoa (sininho e resumo por e-mail). A tabela guarda só a referência do prazo: nome, documento e
-- valor são lidos da origem a cada consulta, com a permissão de quem abre naquele momento.
CREATE TABLE user_notice (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    user_id UUID NOT NULL,
    kind VARCHAR(30) NOT NULL CHECK (kind IN ('PROBATION_END', 'FIXED_TERM_END', 'VACATION_START', 'VACATION_RETURN',
        'ASO_EXPIRY', 'EXAM_EXPIRY', 'TRAINING_EXPIRY', 'PAYABLE_DUE', 'RECEIVABLE_OVERDUE')),
    source_id UUID NOT NULL,
    due_on DATE NOT NULL,
    milestone_days SMALLINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    read_at TIMESTAMPTZ,
    digested_at TIMESTAMPTZ,
    emailed BOOLEAN NOT NULL DEFAULT FALSE,
    FOREIGN KEY (user_id, company_id) REFERENCES company_user (user_id, company_id),
    CONSTRAINT uk_user_notice_occurrence UNIQUE (company_id, user_id, kind, source_id, due_on, milestone_days),
    CHECK (NOT emailed OR digested_at IS NOT NULL)
);

CREATE INDEX ix_user_notice_pending_digest ON user_notice (company_id, user_id) WHERE digested_at IS NULL;

-- Sem linha, o e-mail do assunto está ligado. A escolha nunca libera assunto sem permissão.
CREATE TABLE user_notice_preference (
    company_id UUID NOT NULL,
    user_id UUID NOT NULL,
    topic VARCHAR(20) NOT NULL CHECK (topic IN ('CONTRACT_END', 'VACATION', 'HEALTH', 'TRAINING', 'PAYABLE', 'RECEIVABLE')),
    email_enabled BOOLEAN NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, user_id, topic),
    FOREIGN KEY (user_id, company_id) REFERENCES company_user (user_id, company_id)
);

-- Uma geração por empresa por dia: reinício ou segunda instância não refaz a manhã.
CREATE TABLE user_notice_run (
    company_id UUID NOT NULL REFERENCES company (id),
    run_on DATE NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, run_on)
);
