-- Controle de EPI, entrega 2: entrega, troca, devolução, assinatura e ficha.
-- O número é provisório até a junção com a main.

-- Diarista ou terceirizado que recebe EPI. Opcional e sem documento: só o que sai na ficha.
CREATE TABLE ppe_external_person (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    name VARCHAR(150) NOT NULL CHECK (LENGTH(BTRIM(name)) > 0),
    job_title VARCHAR(150),
    employer_name VARCHAR(150),
    work_id UUID,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_ppe_external_person_id_company UNIQUE (id, company_id),
    FOREIGN KEY (work_id, company_id) REFERENCES obra (id, company_id)
);
CREATE INDEX ix_ppe_external_person_company ON ppe_external_person (company_id, LOWER(name));

-- Um ato com a pessoa: entrega, devolução ou as duas (troca). Assinatura e cancelamento valem para o ato todo.
CREATE TABLE ppe_handover (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    operation_id UUID NOT NULL,
    employee_id UUID,
    external_person_id UUID,
    -- O que a pessoa já tinha antes do sistema: não sai do estoque.
    previous BOOLEAN NOT NULL DEFAULT FALSE,
    warehouse_id UUID,
    work_id UUID,
    occurred_on DATE NOT NULL,
    recorded_by UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    cancelled_at TIMESTAMPTZ,
    cancelled_by UUID,
    cancel_reason VARCHAR(500),
    CONSTRAINT uk_ppe_handover_id_company UNIQUE (id, company_id),
    CONSTRAINT uk_ppe_handover_operation UNIQUE (company_id, operation_id),
    FOREIGN KEY (employee_id, company_id) REFERENCES employee (id, company_id),
    FOREIGN KEY (external_person_id, company_id) REFERENCES ppe_external_person (id, company_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES warehouse (id, company_id),
    FOREIGN KEY (work_id, company_id) REFERENCES obra (id, company_id),
    FOREIGN KEY (recorded_by, company_id) REFERENCES company_user (user_id, company_id),
    FOREIGN KEY (cancelled_by, company_id) REFERENCES company_user (user_id, company_id),
    CHECK ((employee_id IS NULL) <> (external_person_id IS NULL)),
    CHECK (NOT previous OR warehouse_id IS NULL),
    CHECK ((cancelled_at IS NULL) = (cancelled_by IS NULL) AND (cancelled_at IS NULL) = (cancel_reason IS NULL))
);
CREATE INDEX ix_ppe_handover_employee ON ppe_handover (company_id, employee_id, occurred_on DESC) WHERE employee_id IS NOT NULL;
CREATE INDEX ix_ppe_handover_external ON ppe_handover (company_id, external_person_id, occurred_on DESC) WHERE external_person_id IS NOT NULL;

CREATE TABLE ppe_handover_item (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    handover_id UUID NOT NULL,
    position SMALLINT NOT NULL,
    size_id UUID NOT NULL,
    -- Nulo só no que a pessoa já tinha; nesse caso o CA e as validades ficam aqui.
    lot_id UUID,
    cost_work_id UUID,
    used BOOLEAN NOT NULL DEFAULT FALSE,
    quantity INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 10000),
    lot_code VARCHAR(60),
    ca_number VARCHAR(20),
    ca_expires_on DATE,
    manufacturer_expires_on DATE,
    CONSTRAINT uk_ppe_handover_item_id_company UNIQUE (id, company_id),
    FOREIGN KEY (handover_id, company_id) REFERENCES ppe_handover (id, company_id),
    FOREIGN KEY (size_id, company_id) REFERENCES ppe_item_size (id, company_id),
    FOREIGN KEY (lot_id, company_id) REFERENCES ppe_lot (id, company_id),
    FOREIGN KEY (cost_work_id, company_id) REFERENCES obra (id, company_id),
    CHECK (lot_id IS NULL OR (lot_code IS NULL AND ca_number IS NULL AND ca_expires_on IS NULL AND manufacturer_expires_on IS NULL)),
    CHECK (lot_id IS NOT NULL OR (cost_work_id IS NULL AND NOT used)),
    CHECK (NOT used OR cost_work_id IS NULL)
);
CREATE INDEX ix_ppe_handover_item_handover ON ppe_handover_item (company_id, handover_id);

CREATE TABLE ppe_handover_return (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    handover_id UUID NOT NULL,
    item_id UUID NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity > 0),
    reason VARCHAR(20) NOT NULL CHECK (reason IN ('WEAR', 'DAMAGE', 'LOSS', 'SIZE', 'EXPIRED', 'NO_LONGER_NEEDED')),
    destination VARCHAR(20) NOT NULL CHECK (destination IN ('RETURNED', 'DISCARDED', 'LOST')),
    note VARCHAR(500),
    -- Só o devolvido em bom estado: espera alguém conferir a higienização.
    resolution VARCHAR(20) CHECK (resolution IN ('RESTOCKED', 'DISCARDED')),
    restocked_lot_id UUID,
    resolved_by UUID,
    resolved_at TIMESTAMPTZ,
    CONSTRAINT uk_ppe_handover_return_id_company UNIQUE (id, company_id),
    FOREIGN KEY (handover_id, company_id) REFERENCES ppe_handover (id, company_id),
    FOREIGN KEY (item_id, company_id) REFERENCES ppe_handover_item (id, company_id),
    FOREIGN KEY (restocked_lot_id, company_id) REFERENCES ppe_lot (id, company_id),
    FOREIGN KEY (resolved_by, company_id) REFERENCES company_user (user_id, company_id),
    CHECK ((reason = 'LOSS') = (destination = 'LOST')),
    CHECK (resolution IS NULL OR destination = 'RETURNED'),
    CHECK ((resolution IS NULL) = (resolved_by IS NULL) AND (resolution IS NULL) = (resolved_at IS NULL)),
    CHECK ((resolution IS NOT DISTINCT FROM 'RESTOCKED') = (restocked_lot_id IS NOT NULL))
);
CREATE INDEX ix_ppe_handover_return_item ON ppe_handover_return (company_id, item_id);
CREATE INDEX ix_ppe_handover_return_waiting ON ppe_handover_return (company_id) WHERE destination = 'RETURNED' AND resolution IS NULL;

-- O arquivo fica no armazenamento privado. Vale a maior sequência; a anterior não é apagada.
CREATE TABLE ppe_signature (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    handover_id UUID NOT NULL,
    sequence INTEGER NOT NULL CHECK (sequence > 0),
    method VARCHAR(10) NOT NULL CHECK (method IN ('DRAWN', 'PAPER')),
    content_type VARCHAR(30) NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg', 'application/pdf')),
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 8388608),
    sha256 VARCHAR(64) NOT NULL,
    encrypted BOOLEAN NOT NULL,
    collected_by UUID NOT NULL,
    collected_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_ppe_signature_sequence UNIQUE (handover_id, sequence),
    FOREIGN KEY (handover_id, company_id) REFERENCES ppe_handover (id, company_id),
    FOREIGN KEY (collected_by, company_id) REFERENCES company_user (user_id, company_id),
    CHECK (method = 'PAPER' OR content_type = 'image/png')
);

CREATE TABLE ppe_item_photo (
    item_id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    file_id UUID NOT NULL,
    content_type VARCHAR(30) NOT NULL CHECK (content_type IN ('image/png', 'image/jpeg')),
    size_bytes INTEGER NOT NULL CHECK (size_bytes BETWEEN 1 AND 8388608),
    sha256 VARCHAR(64) NOT NULL,
    uploaded_by UUID NOT NULL,
    uploaded_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (item_id, company_id) REFERENCES ppe_item (id, company_id),
    FOREIGN KEY (uploaded_by, company_id) REFERENCES company_user (user_id, company_id)
);

-- Novo e usado do mesmo lote são saldos separados. O usado já teve o custo contado: fica no estoque geral, sem valor.
ALTER TABLE ppe_stock_movement ADD COLUMN used BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE ppe_stock_movement DROP CONSTRAINT ppe_stock_movement_kind_check;
ALTER TABLE ppe_stock_movement ADD CONSTRAINT ppe_stock_movement_kind_check CHECK (kind IN ('PURCHASE', 'PURCHASE_CANCEL',
    'INITIAL_COUNT', 'ADJUSTMENT', 'DELIVERY', 'DELIVERY_CANCEL', 'RETURN', 'RETURN_CANCEL'));
ALTER TABLE ppe_stock_movement ADD CONSTRAINT ck_ppe_stock_movement_handover CHECK (
    (kind NOT IN ('DELIVERY', 'RETURN_CANCEL') OR quantity < 0) AND (kind NOT IN ('DELIVERY_CANCEL', 'RETURN') OR quantity > 0));
ALTER TABLE ppe_stock_movement ADD CONSTRAINT ck_ppe_stock_movement_used CHECK (
    (NOT used OR cost_work_id IS NULL) AND (kind NOT IN ('RETURN', 'RETURN_CANCEL') OR used)
    AND (NOT used OR kind NOT IN ('PURCHASE', 'PURCHASE_CANCEL', 'INITIAL_COUNT')));

CREATE OR REPLACE FUNCTION protect_ppe_stock_balance() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM ppe_lot WHERE id = NEW.lot_id FOR UPDATE;
    IF (SELECT COALESCE(SUM(quantity), 0) FROM ppe_stock_movement
        WHERE company_id = NEW.company_id AND lot_id = NEW.lot_id AND warehouse_id = NEW.warehouse_id AND used = NEW.used
          AND cost_work_id IS NOT DISTINCT FROM NEW.cost_work_id) < 0 THEN
        RAISE EXCEPTION 'PPE stock cannot be negative' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END; $$;

-- Só dá para cancelar o ato, uma vez, sem mudar mais nada.
CREATE FUNCTION protect_ppe_handover() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.cancelled_at IS NULL AND NEW.cancelled_at IS NOT NULL
        AND (TO_JSONB(NEW) - 'cancelled_at' - 'cancelled_by' - 'cancel_reason')
            = (TO_JSONB(OLD) - 'cancelled_at' - 'cancelled_by' - 'cancel_reason') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'PPE handover can only be cancelled' USING ERRCODE = '23514';
END; $$;

-- A devolução só ganha a conferência da higienização, uma vez.
CREATE FUNCTION protect_ppe_return() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.resolution IS NULL AND NEW.resolution IS NOT NULL
        AND (TO_JSONB(NEW) - 'resolution' - 'restocked_lot_id' - 'resolved_by' - 'resolved_at')
            = (TO_JSONB(OLD) - 'resolution' - 'restocked_lot_id' - 'resolved_by' - 'resolved_at') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'PPE return can only be resolved' USING ERRCODE = '23514';
END; $$;

-- Última barreira: ninguém devolve mais do que recebeu, nem o item de um ato cancelado ou de outra pessoa.
CREATE FUNCTION protect_ppe_return_quantity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE delivered RECORD;
BEGIN
    SELECT i.quantity, h.cancelled_at, h.employee_id, h.external_person_id INTO delivered
        FROM ppe_handover_item i JOIN ppe_handover h ON h.id = i.handover_id
        WHERE i.id = NEW.item_id AND i.company_id = NEW.company_id FOR UPDATE OF i;
    IF delivered.cancelled_at IS NOT NULL
        OR NOT EXISTS (SELECT 1 FROM ppe_handover h WHERE h.id = NEW.handover_id
            AND h.employee_id IS NOT DISTINCT FROM delivered.employee_id
            AND h.external_person_id IS NOT DISTINCT FROM delivered.external_person_id)
        OR (SELECT SUM(r.quantity) FROM ppe_handover_return r JOIN ppe_handover h ON h.id = r.handover_id
            WHERE r.item_id = NEW.item_id AND h.cancelled_at IS NULL) > delivered.quantity THEN
        RAISE EXCEPTION 'PPE return does not match the delivery' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END; $$;

CREATE TRIGGER trg_ppe_handover_history BEFORE UPDATE OR DELETE ON ppe_handover FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_handover();
CREATE TRIGGER trg_ppe_handover_item_immutable BEFORE UPDATE OR DELETE ON ppe_handover_item FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_history();
CREATE TRIGGER trg_ppe_handover_return_history BEFORE UPDATE OR DELETE ON ppe_handover_return FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_return();
CREATE TRIGGER trg_ppe_handover_return_quantity AFTER INSERT ON ppe_handover_return FOR EACH ROW
    EXECUTE FUNCTION protect_ppe_return_quantity();
CREATE TRIGGER trg_ppe_signature_immutable BEFORE UPDATE OR DELETE ON ppe_signature FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_history();

INSERT INTO permission (id, module, action, active) VALUES
    ('00000000-0000-0000-0000-000000015007', 'PPE', 'DELIVER_PPE', TRUE),
    ('00000000-0000-0000-0000-000000015008', 'PPE', 'EXPORT', TRUE);
