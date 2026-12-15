-- Exclusão de empresa encerrada (V130): a auditoria continua imutável, mas a transação de exclusão
-- (canteiro.tenant_purge = 'on') pode APENAS esvaziar o conteúdo pessoal de um registro.
-- Continua proibido: apagar registros e alterar quem, o quê, quando, módulo, entidade ou origem.

CREATE OR REPLACE FUNCTION prevent_audit_event_mutation() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'UPDATE'
       AND coalesce(current_setting('canteiro.tenant_purge', true), '') = 'on'
       AND NEW.id = OLD.id
       AND NEW.company_id IS NOT DISTINCT FROM OLD.company_id
       AND NEW.actor_user_id IS NOT DISTINCT FROM OLD.actor_user_id
       AND NEW.actor_type = OLD.actor_type
       AND NEW.module = OLD.module
       AND NEW.action = OLD.action
       AND NEW.entity_type = OLD.entity_type
       AND NEW.entity_id IS NOT DISTINCT FROM OLD.entity_id
       AND NEW.occurred_at = OLD.occurred_at
       AND NEW.created_at = OLD.created_at
       AND NEW.origin IS NOT DISTINCT FROM OLD.origin
       AND NEW.support_context IS NOT DISTINCT FROM OLD.support_context
       AND NEW.correlation_id IS NOT DISTINCT FROM OLD.correlation_id
       AND (NEW.before_data IS NULL OR NEW.before_data = OLD.before_data)
       AND (NEW.after_data IS NULL OR NEW.after_data = OLD.after_data)
       AND (NEW.metadata = '{}'::jsonb OR NEW.metadata = OLD.metadata)
       AND (NEW.actor_display_name IS NULL OR NEW.actor_display_name IS NOT DISTINCT FROM OLD.actor_display_name)
       AND (NEW.entity_display_name IS NULL OR NEW.entity_display_name IS NOT DISTINCT FROM OLD.entity_display_name)
       AND (NEW.entity_display_reference IS NULL OR NEW.entity_display_reference IS NOT DISTINCT FROM OLD.entity_display_reference)
       AND (NEW.event_summary IS NULL OR NEW.event_summary IS NOT DISTINCT FROM OLD.event_summary)
    THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'audit_event is immutable';
END;
$$ LANGUAGE plpgsql;
