-- Controle de EPI, entrega 1: almoxarifado, cadastro, compra por lote e saldo por movimentação.
-- O número é provisório até a junção com a main (V148 e V149 são do Diário).

CREATE TABLE warehouse (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    name VARCHAR(120) NOT NULL CHECK (LENGTH(BTRIM(name)) > 0),
    -- Lugar físico. Estar dentro da obra não diz de quem é o custo do material.
    work_id UUID,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_warehouse_id_company UNIQUE (id, company_id),
    FOREIGN KEY (work_id, company_id) REFERENCES obra (id, company_id)
);
CREATE UNIQUE INDEX uk_warehouse_company_name ON warehouse (company_id, LOWER(BTRIM(name)));

CREATE TABLE ppe_item (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    name VARCHAR(150) NOT NULL CHECK (LENGTH(BTRIM(name)) > 0),
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('HEAD', 'EYES_FACE', 'HEARING', 'RESPIRATORY', 'TRUNK', 'UPPER_LIMBS',
        'LOWER_LIMBS', 'FULL_BODY', 'FALL_PROTECTION', 'UNIFORM', 'OTHER')),
    delivery_unit VARCHAR(10) NOT NULL CHECK (delivery_unit IN ('PIECE', 'PAIR')),
    has_ca BOOLEAN NOT NULL,
    must_return BOOLEAN NOT NULL,
    replacement_days INTEGER CHECK (replacement_days BETWEEN 1 AND 3650),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_ppe_item_id_company UNIQUE (id, company_id)
);
CREATE UNIQUE INDEX uk_ppe_item_company_name ON ppe_item (company_id, LOWER(BTRIM(name)));

-- Item sem tamanho tem uma única linha com label nulo; o saldo sempre aponta para um tamanho.
CREATE TABLE ppe_item_size (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL,
    item_id UUID NOT NULL,
    label VARCHAR(30) CHECK (label IS NULL OR LENGTH(BTRIM(label)) > 0),
    position SMALLINT NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT uk_ppe_item_size_id_company UNIQUE (id, company_id),
    FOREIGN KEY (item_id, company_id) REFERENCES ppe_item (id, company_id)
);
CREATE UNIQUE INDEX uk_ppe_item_size_label ON ppe_item_size (item_id, LOWER(BTRIM(COALESCE(label, ''))));

CREATE TABLE ppe_minimum_stock (
    company_id UUID NOT NULL,
    warehouse_id UUID NOT NULL,
    item_id UUID NOT NULL,
    minimum_quantity INTEGER NOT NULL CHECK (minimum_quantity BETWEEN 1 AND 1000000),
    PRIMARY KEY (company_id, warehouse_id, item_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES warehouse (id, company_id),
    FOREIGN KEY (item_id, company_id) REFERENCES ppe_item (id, company_id)
);

CREATE TABLE ppe_purchase (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    operation_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    warehouse_id UUID NOT NULL,
    -- Dono do custo: nulo é estoque geral da empresa.
    cost_work_id UUID,
    supplier_id UUID,
    supplier_name VARCHAR(255),
    bought_on DATE NOT NULL,
    bought_by VARCHAR(150) NOT NULL CHECK (LENGTH(BTRIM(bought_by)) > 0),
    document_number VARCHAR(60),
    items_amount NUMERIC(19, 2) NOT NULL CHECK (items_amount > 0),
    freight_amount NUMERIC(19, 2) NOT NULL CHECK (freight_amount >= 0),
    discount_amount NUMERIC(19, 2) NOT NULL CHECK (discount_amount >= 0),
    total_amount NUMERIC(19, 2) NOT NULL CHECK (total_amount > 0),
    recorded_by UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    cancelled_at TIMESTAMPTZ,
    cancelled_by UUID,
    cancel_reason VARCHAR(500),
    CONSTRAINT uk_ppe_purchase_id_company UNIQUE (id, company_id),
    CONSTRAINT uk_ppe_purchase_operation UNIQUE (company_id, operation_id),
    FOREIGN KEY (warehouse_id, company_id) REFERENCES warehouse (id, company_id),
    FOREIGN KEY (cost_work_id, company_id) REFERENCES obra (id, company_id),
    FOREIGN KEY (supplier_id, company_id) REFERENCES supplier (id, company_id),
    FOREIGN KEY (recorded_by, company_id) REFERENCES company_user (user_id, company_id),
    FOREIGN KEY (cancelled_by, company_id) REFERENCES company_user (user_id, company_id),
    CHECK (total_amount = items_amount + freight_amount - discount_amount),
    CHECK ((supplier_id IS NULL) <> (supplier_name IS NULL)),
    CHECK ((cancelled_at IS NULL) = (cancelled_by IS NULL) AND (cancelled_at IS NULL) = (cancel_reason IS NULL))
);
CREATE INDEX ix_ppe_purchase_company_date ON ppe_purchase (company_id, bought_on DESC, id);

-- Cada escolha de pagamento é uma linha nova; vale a de maior sequência. A situação da conta é lida do financeiro.
CREATE TABLE ppe_purchase_payment (
    company_id UUID NOT NULL,
    purchase_id UUID NOT NULL,
    sequence INTEGER NOT NULL CHECK (sequence > 0),
    mode VARCHAR(20) NOT NULL CHECK (mode IN ('PAID', 'TO_PAY', 'EXISTING')),
    -- Conta criada pela compra: mesma operação do contas a pagar, inclusive enquanto aguarda aprovação.
    payable_operation_id UUID,
    -- Conta que já existia.
    financial_group_id UUID,
    paid_on DATE,
    payment_method VARCHAR(20),
    recorded_by UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, purchase_id, sequence),
    CONSTRAINT uk_ppe_purchase_payment_operation UNIQUE (company_id, payable_operation_id),
    FOREIGN KEY (purchase_id, company_id) REFERENCES ppe_purchase (id, company_id),
    FOREIGN KEY (financial_group_id, company_id) REFERENCES payable_financial_group (id, company_id),
    FOREIGN KEY (recorded_by, company_id) REFERENCES company_user (user_id, company_id),
    CHECK ((mode = 'EXISTING') = (financial_group_id IS NOT NULL)),
    CHECK ((mode = 'EXISTING') = (payable_operation_id IS NULL)),
    CHECK ((mode = 'PAID') = (paid_on IS NOT NULL) AND (mode = 'PAID') = (payment_method IS NOT NULL))
);
CREATE INDEX ix_ppe_purchase_payment_group ON ppe_purchase_payment (company_id, financial_group_id)
    WHERE financial_group_id IS NOT NULL;

CREATE TABLE ppe_lot (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    size_id UUID NOT NULL,
    purchase_id UUID,
    lot_code VARCHAR(60),
    ca_number VARCHAR(20),
    ca_expires_on DATE,
    manufacturer_expires_on DATE,
    -- Data da compra ou da contagem inicial.
    entered_on DATE NOT NULL,
    quantity INTEGER NOT NULL CHECK (quantity BETWEEN 1 AND 1000000),
    items_amount NUMERIC(19, 2),
    -- Valor com frete e desconto rateados. Nulo é "sem valor" (contagem inicial), nunca zero.
    total_cost NUMERIC(19, 2) CHECK (total_cost >= 0),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_ppe_lot_id_company UNIQUE (id, company_id),
    FOREIGN KEY (size_id, company_id) REFERENCES ppe_item_size (id, company_id),
    FOREIGN KEY (purchase_id, company_id) REFERENCES ppe_purchase (id, company_id),
    CHECK ((purchase_id IS NULL) = (total_cost IS NULL) AND (purchase_id IS NULL) = (items_amount IS NULL))
);
CREATE INDEX ix_ppe_lot_size ON ppe_lot (company_id, size_id);
CREATE INDEX ix_ppe_lot_purchase ON ppe_lot (company_id, purchase_id) WHERE purchase_id IS NOT NULL;

CREATE TABLE ppe_stock_movement (
    id UUID PRIMARY KEY,
    company_id UUID NOT NULL REFERENCES company (id),
    operation_id UUID NOT NULL,
    kind VARCHAR(20) NOT NULL CHECK (kind IN ('PURCHASE', 'PURCHASE_CANCEL', 'INITIAL_COUNT', 'ADJUSTMENT')),
    warehouse_id UUID NOT NULL,
    lot_id UUID NOT NULL,
    cost_work_id UUID,
    quantity INTEGER NOT NULL CHECK (quantity <> 0),
    occurred_on DATE NOT NULL,
    reason VARCHAR(500),
    recorded_by UUID NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (warehouse_id, company_id) REFERENCES warehouse (id, company_id),
    FOREIGN KEY (lot_id, company_id) REFERENCES ppe_lot (id, company_id),
    FOREIGN KEY (cost_work_id, company_id) REFERENCES obra (id, company_id),
    FOREIGN KEY (recorded_by, company_id) REFERENCES company_user (user_id, company_id),
    CHECK (kind NOT IN ('PURCHASE', 'INITIAL_COUNT') OR quantity > 0),
    CHECK (kind <> 'PURCHASE_CANCEL' OR quantity < 0),
    CHECK (kind NOT IN ('ADJUSTMENT', 'PURCHASE_CANCEL') OR LENGTH(BTRIM(COALESCE(reason, ''))) > 0)
);
CREATE INDEX ix_ppe_stock_movement_balance ON ppe_stock_movement (company_id, lot_id, warehouse_id);
CREATE INDEX ix_ppe_stock_movement_warehouse ON ppe_stock_movement (company_id, warehouse_id, recorded_at DESC);

-- Reenvio de contagem inicial e acerto. A compra guarda a própria operação.
CREATE TABLE ppe_stock_operation (
    company_id UUID NOT NULL REFERENCES company (id),
    operation_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, operation_id)
);

CREATE FUNCTION protect_ppe_history() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'PPE history is immutable' USING ERRCODE = '23514';
END; $$;

CREATE FUNCTION protect_ppe_purchase() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'UPDATE' AND OLD.cancelled_at IS NULL AND NEW.cancelled_at IS NOT NULL
        AND (TO_JSONB(NEW) - 'cancelled_at' - 'cancelled_by' - 'cancel_reason')
            = (TO_JSONB(OLD) - 'cancelled_at' - 'cancelled_by' - 'cancel_reason') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'PPE purchase can only be cancelled' USING ERRCODE = '23514';
END; $$;

-- Última barreira: nem um erro de código grava saldo negativo. A trava do lote é da aplicação.
CREATE FUNCTION protect_ppe_stock_balance() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM ppe_lot WHERE id = NEW.lot_id FOR UPDATE;
    IF (SELECT COALESCE(SUM(quantity), 0) FROM ppe_stock_movement
        WHERE company_id = NEW.company_id AND lot_id = NEW.lot_id AND warehouse_id = NEW.warehouse_id
          AND cost_work_id IS NOT DISTINCT FROM NEW.cost_work_id) < 0 THEN
        RAISE EXCEPTION 'PPE stock cannot be negative' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END; $$;

CREATE TRIGGER trg_ppe_stock_movement_balance AFTER INSERT ON ppe_stock_movement FOR EACH ROW
    EXECUTE FUNCTION protect_ppe_stock_balance();
CREATE TRIGGER trg_ppe_stock_movement_immutable BEFORE UPDATE OR DELETE ON ppe_stock_movement FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_history();
CREATE TRIGGER trg_ppe_lot_immutable BEFORE UPDATE OR DELETE ON ppe_lot FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_history();
CREATE TRIGGER trg_ppe_purchase_payment_immutable BEFORE UPDATE OR DELETE ON ppe_purchase_payment FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_history();
CREATE TRIGGER trg_ppe_purchase_history BEFORE UPDATE OR DELETE ON ppe_purchase FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on') EXECUTE FUNCTION protect_ppe_purchase();

-- Só as permissões que já fazem algo nesta entrega. As de entrega, inspeção e ficha chegam com elas.
INSERT INTO permission (id, module, action, active) VALUES
    ('00000000-0000-0000-0000-000000015001', 'PPE', 'READ', TRUE),
    ('00000000-0000-0000-0000-000000015002', 'PPE', 'MANAGE_PPE_CATALOG', TRUE),
    ('00000000-0000-0000-0000-000000015003', 'PPE', 'MANAGE_PPE_PURCHASES', TRUE),
    ('00000000-0000-0000-0000-000000015004', 'PPE', 'ADJUST_PPE_STOCK', TRUE),
    ('00000000-0000-0000-0000-000000015005', 'PPE', 'VIEW_PPE_COSTS', TRUE),
    ('00000000-0000-0000-0000-000000015006', 'PPE', 'ACCESS_ALL_WAREHOUSES', TRUE);
