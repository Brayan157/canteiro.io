-- Pagador do título: quem recebeu a NF e paga. Vazio = cliente da obra.
ALTER TABLE receivable ADD COLUMN payer_customer_id UUID;
ALTER TABLE receivable ADD COLUMN payer_source VARCHAR(20);
ALTER TABLE receivable ADD CONSTRAINT fk_receivable_payer_customer
    FOREIGN KEY (payer_customer_id, company_id) REFERENCES final_customer (id, company_id);
ALTER TABLE receivable ADD CONSTRAINT ck_receivable_payer_source CHECK (
    (payer_customer_id IS NULL AND payer_source IS NULL)
    OR (payer_customer_id IS NOT NULL AND payer_source IN ('INVOICE_XML', 'MANUAL'))
);
CREATE INDEX ix_receivable_company_payer ON receivable (company_id, payer_customer_id)
    WHERE payer_customer_id IS NOT NULL;

-- Título renegociado continua com o mesmo pagador do título de origem.
CREATE FUNCTION inherit_receivable_payer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NEW.renegotiation_source_receivable_id IS NOT NULL AND NEW.payer_customer_id IS NULL THEN
  SELECT payer_customer_id, payer_source INTO NEW.payer_customer_id, NEW.payer_source
  FROM receivable WHERE id = NEW.renegotiation_source_receivable_id AND company_id = NEW.company_id;
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER trg_receivable_inherit_payer BEFORE INSERT ON receivable
 FOR EACH ROW EXECUTE FUNCTION inherit_receivable_payer();
