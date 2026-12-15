-- Exclusão dos dados de empresa encerrada, depois do prazo de consulta (padrão 90 dias).
-- A rotina TenantDataPurgeService marca a própria transação com SET LOCAL canteiro.tenant_purge = 'on';
-- só nessa transação os gatilhos de imutabilidade abaixo deixam de agir. Fora dela, tudo continua protegido.

CREATE TABLE company_data_purge (
    company_id UUID PRIMARY KEY REFERENCES company (id),
    subscription_id UUID NOT NULL REFERENCES subscription (id),
    ended_on DATE NOT NULL,
    purged_at TIMESTAMPTZ NOT NULL,
    deleted_rows INTEGER NOT NULL CHECK (deleted_rows >= 0),
    anonymized_users INTEGER NOT NULL CHECK (anonymized_users >= 0),
    files_deleted_at TIMESTAMPTZ,
    deleted_files INTEGER CHECK (deleted_files IS NULL OR deleted_files >= 0),
    CHECK ((files_deleted_at IS NULL) = (deleted_files IS NULL))
);

CREATE INDEX ix_company_data_purge_files_pending ON company_data_purge (purged_at) WHERE files_deleted_at IS NULL;

DROP TRIGGER trg_billing_allocation_net_basis ON billing_allocation;
CREATE TRIGGER trg_billing_allocation_net_basis BEFORE DELETE OR UPDATE ON billing_allocation FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_billing_allocation_net_basis();

DROP TRIGGER trg_financial_category_history ON financial_category;
CREATE TRIGGER trg_financial_category_history BEFORE DELETE OR UPDATE ON financial_category FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_payable_catalog_history();

DROP TRIGGER invoice_snapshot_immutable ON invoice_financial_snapshot;
CREATE TRIGGER invoice_snapshot_immutable BEFORE DELETE OR UPDATE ON invoice_financial_snapshot FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_invoice_snapshot_mutation();

DROP TRIGGER trg_invoice_settlement_line_immutable ON invoice_settlement_line;
CREATE TRIGGER trg_invoice_settlement_line_immutable BEFORE DELETE OR UPDATE ON invoice_settlement_line FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_invoice_settlement_operation_immutable ON invoice_settlement_operation;
CREATE TRIGGER trg_invoice_settlement_operation_immutable BEFORE DELETE OR UPDATE ON invoice_settlement_operation FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_invoice_settlement_operation();

DROP TRIGGER trg_invoice_tax_operation_immutable ON invoice_tax_operation;
CREATE TRIGGER trg_invoice_tax_operation_immutable BEFORE DELETE OR UPDATE ON invoice_tax_operation FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_invoice_tax_operation();

DROP TRIGGER trg_invoice_xml_snapshot_immutable ON invoice_xml_fiscal_snapshot;
CREATE TRIGGER trg_invoice_xml_snapshot_immutable BEFORE DELETE OR UPDATE ON invoice_xml_fiscal_snapshot FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_invoice_xml_snapshot_mutation();

DROP TRIGGER trg_measurement_composition_adjustment_immutable ON measurement_composition_adjustment;
CREATE TRIGGER trg_measurement_composition_adjustment_immutable BEFORE DELETE OR UPDATE ON measurement_composition_adjustment FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_measurement_service_retirement_immutable ON measurement_continuous_service_retirement;
CREATE TRIGGER trg_measurement_service_retirement_immutable BEFORE DELETE OR UPDATE ON measurement_continuous_service_retirement FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_measurement_composition_immutable ON measurement_contract_composition;
CREATE TRIGGER trg_measurement_composition_immutable BEFORE DELETE OR UPDATE ON measurement_contract_composition FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_measurement_discount_prevent_non_draft_change ON measurement_discount;
CREATE TRIGGER trg_measurement_discount_prevent_non_draft_change BEFORE INSERT OR DELETE OR UPDATE ON measurement_discount FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_non_draft_measurement_discount_change();

DROP TRIGGER trg_measurement_recognition_immutable ON measurement_item_recognition;
CREATE TRIGGER trg_measurement_recognition_immutable BEFORE DELETE OR UPDATE ON measurement_item_recognition FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_measurement_item_service_immutable ON measurement_item_service;
CREATE TRIGGER trg_measurement_item_service_immutable BEFORE DELETE OR UPDATE ON measurement_item_service FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_measurement_item_service_binding();

DROP TRIGGER trg_measurement_item_prevent_accepted_change ON measurement_item;
CREATE TRIGGER trg_measurement_item_prevent_accepted_change BEFORE INSERT OR DELETE OR UPDATE ON measurement_item FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_accepted_measurement_item_change();

DROP TRIGGER trg_net_billing_operation ON net_billing_operation;
CREATE TRIGGER trg_net_billing_operation BEFORE DELETE OR UPDATE ON net_billing_operation FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_net_billing_operation();

DROP TRIGGER protect_payable_group_history ON payable_financial_group;
CREATE TRIGGER protect_payable_group_history BEFORE DELETE OR UPDATE ON payable_financial_group FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_operational_payable_history();

DROP TRIGGER protect_payable_payment_instruction ON payable_payment_instruction;
CREATE TRIGGER protect_payable_payment_instruction BEFORE DELETE OR UPDATE ON payable_payment_instruction FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_payable_payment_instruction();

DROP TRIGGER trg_payable_settlement_operation_immutable ON payable_settlement_operation;
CREATE TRIGGER trg_payable_settlement_operation_immutable BEFORE DELETE OR UPDATE ON payable_settlement_operation FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_payable_settlement_change();

DROP TRIGGER trg_payable_settlement_immutable ON payable_settlement;
CREATE TRIGGER trg_payable_settlement_immutable BEFORE DELETE OR UPDATE ON payable_settlement FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_payable_settlement_change();

DROP TRIGGER protect_payable_history ON payable;
CREATE TRIGGER protect_payable_history BEFORE DELETE OR UPDATE ON payable FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_operational_payable_history();

DROP TRIGGER trg_receivable_credit_immutable ON receivable_credit;
CREATE TRIGGER trg_receivable_credit_immutable BEFORE DELETE OR UPDATE ON receivable_credit FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_receivable_attribution_immutable ON receivable_settlement_allocation;
CREATE TRIGGER trg_receivable_attribution_immutable BEFORE DELETE OR UPDATE ON receivable_settlement_allocation FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_measurement_origin_ledger_mutation();

DROP TRIGGER trg_receivable_origin_immutable ON receivable;
CREATE TRIGGER trg_receivable_origin_immutable BEFORE DELETE OR UPDATE ON receivable FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_receivable_origin();

DROP TRIGGER trg_supplier_history ON supplier;
CREATE TRIGGER trg_supplier_history BEFORE DELETE OR UPDATE ON supplier FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION protect_payable_catalog_history();

DROP TRIGGER trg_work_diary_activity_immutable ON work_diary_activity;
CREATE TRIGGER trg_work_diary_activity_immutable BEFORE DELETE OR UPDATE ON work_diary_activity FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_work_diary_history_mutation();

DROP TRIGGER trg_work_diary_occurrence_immutable ON work_diary_occurrence;
CREATE TRIGGER trg_work_diary_occurrence_immutable BEFORE DELETE OR UPDATE ON work_diary_occurrence FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_work_diary_history_mutation();

DROP TRIGGER trg_work_diary_plan_history ON work_diary_plan;
CREATE TRIGGER trg_work_diary_plan_history BEFORE DELETE OR UPDATE ON work_diary_plan FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_official_work_diary_plan_mutation();

DROP TRIGGER trg_work_diary_revision_immutable ON work_diary_revision;
CREATE TRIGGER trg_work_diary_revision_immutable BEFORE DELETE OR UPDATE ON work_diary_revision FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_work_diary_history_mutation();

DROP TRIGGER trg_work_time_entry_immutable ON work_time_entry;
CREATE TRIGGER trg_work_time_entry_immutable BEFORE DELETE OR UPDATE ON work_time_entry FOR EACH ROW
    WHEN (coalesce(current_setting('canteiro.tenant_purge', true), '') <> 'on')
    EXECUTE FUNCTION prevent_work_diary_history_mutation();
