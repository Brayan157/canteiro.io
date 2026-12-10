INSERT INTO permission (id, module, action, active)
VALUES ('00000000-0000-0000-0000-000000001297', 'RECEIVABLES', 'SEND_NOTICE', TRUE)
ON CONFLICT (module, action) DO NOTHING;

CREATE TABLE receivable_notice (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    receivable_id UUID NOT NULL,
    contract_id UUID NOT NULL,
    requested_by UUID NOT NULL,
    operation_id UUID NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('SENDING', 'SENT', 'DELIVERY_UNKNOWN', 'CANCELLED')),
    currency VARCHAR(3) NOT NULL CHECK (currency IN ('BRL', 'EUR', 'USD')),
    outstanding_amount NUMERIC(19,2) NOT NULL CHECK (outstanding_amount > 0),
    due_on DATE NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    sent_at TIMESTAMPTZ CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
    FOREIGN KEY (receivable_id, company_id, contract_id) REFERENCES receivable(id, company_id, contract_id),
    FOREIGN KEY (requested_by, company_id) REFERENCES company_user(user_id, company_id),
    UNIQUE (company_id, operation_id)
);

CREATE INDEX ix_receivable_notice_history ON receivable_notice (company_id, receivable_id, created_at DESC, id DESC);
CREATE UNIQUE INDEX ux_receivable_notice_unresolved ON receivable_notice (company_id, receivable_id)
    WHERE status IN ('SENDING', 'DELIVERY_UNKNOWN');
