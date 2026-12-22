package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionDataRetentionPolicy;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Apaga os dados operacionais da empresa cuja assinatura terminou há mais que o prazo de retenção.
 *
 * <p>Fica o que é do próprio Canteiro: a empresa (inativa e sem logo), assinatura, cobranças e comprovantes da
 * plataforma, o vínculo usuário-empresa citado nos pedidos de cancelamento e a auditoria. Os usuários da empresa
 * são anonimizados, porque a auditoria os referencia. Toda outra tabela com {@code company_id} é apagada, inclusive
 * as criadas no futuro; por isso a lista do que fica é fechada e conferida em teste.
 */
@Slf4j
@Service
public class CompanyDataPurgeService {

    /** Tabelas com company_id que NÃO são apagadas. Qualquer outra tabela da empresa sai. */
    public static final Set<String> RETAINED_TABLES = Set.of(
            "audit_event", "company_onboarding_plan_selection", "company_subscription_access", "company_user",
            "platform_charge", "platform_charge_manual_payment", "platform_charge_notice", "platform_gateway_customer",
            "subscription", "subscription_service_request", "subscription_price_adjustment", "subscription_courtesy", "trust_unlock", "company_data_purge"
    );

    /** Pastas da empresa no armazenamento principal. Comprovantes de mensalidade (platform-charges/) ficam. */
    static List<String> filePrefixes(UUID companyId) {
        return List.of("companies/" + companyId + "/", companyId + "/", "invoices/" + companyId + "/",
                "measurements/" + companyId + "/", "payables/" + companyId + "/",
                "payables/supplier-invoice/" + companyId + "/", "receivable-settlements/" + companyId + "/");
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final AuditEventRecorder audit;
    private final SubscriptionDataRetentionPolicy retention;
    private final Clock clock;
    private final StorageProvider storage;
    private final ObjectProvider<StorageProvider> asoStorage;

    public CompanyDataPurgeService(NamedParameterJdbcTemplate jdbc, TransactionTemplate transactions,
                                   AuditEventRecorder audit, SubscriptionDataRetentionPolicy retention, Clock clock,
                                   StorageProvider storage,
                                   @Qualifier("asoAttachmentStorage") ObjectProvider<StorageProvider> asoStorage) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.audit = audit;
        this.retention = retention;
        this.clock = clock;
        this.storage = storage;
        this.asoStorage = asoStorage;
    }

    public record Due(UUID companyId, UUID subscriptionId, LocalDate endedOn) { }

    public record Result(int purged, int filesCleaned, int failed) { }

    public Result processDue() {
        int purged = 0;
        int failed = 0;
        for (Due due : due()) {
            try {
                if (Boolean.TRUE.equals(transactions.execute(status -> purge(due)))) purged++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Falha ao apagar os dados da empresa {}. Nova tentativa no próximo ciclo.", due.companyId(), failure);
            }
        }
        try {
            transactions.executeWithoutResult(status -> eraseExpiredAccessRecords());
        } catch (RuntimeException failure) {
            failed++;
            log.warn("Falha ao apagar o IP dos acessos vencidos de empresas excluídas. Nova tentativa no próximo ciclo.", failure);
        }
        int cleaned = 0;
        for (UUID companyId : pendingFiles()) {
            try {
                deleteFiles(companyId);
                cleaned++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Falha ao apagar os arquivos da empresa {}. Nova tentativa no próximo ciclo.", companyId, failure);
            }
        }
        return new Result(purged, cleaned, failed);
    }

    /** Empresas cujo encerramento já foi registrado e cujo prazo de consulta acabou, ainda não apagadas. */
    List<Due> due() {
        LocalDate latestEndedOn = LocalDate.now(clock).minusDays(retention.retentionDays());
        return jdbc.query("""
                select r.company_id, r.subscription_id, min(r.effective_on) as ended_on
                from subscription_service_request r
                join subscription_termination t on t.request_id = r.id
                where r.request_type = 'CANCEL'
                  and r.subscription_id = (select s.id from subscription s where s.company_id = r.company_id
                                           order by s.created_at desc, s.id limit 1)
                  and not exists (select from company_data_purge p where p.company_id = r.company_id)
                group by r.company_id, r.subscription_id
                having min(r.effective_on) <= :latest
                """, Map.of("latest", latestEndedOn),
                (rs, n) -> new Due(rs.getObject("company_id", UUID.class), rs.getObject("subscription_id", UUID.class),
                        rs.getObject("ended_on", LocalDate.class)));
    }

    private boolean purge(Due due) {
        Map<String, Object> company = Map.of("company", due.companyId());
        jdbc.queryForObject("select id from company where id = :company for update", company, UUID.class);
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select from company_data_purge where company_id = :company)", company, Boolean.class))) {
            return false;
        }
        // Libera os gatilhos de imutabilidade só nesta transação (ver V130).
        jdbc.queryForObject("select set_config('canteiro.tenant_purge', 'on', true)", Map.of(), String.class);
        // Chaves adiáveis (ex.: diário -> revisão atual) fecham ciclos; conferidas só no fim, com tudo apagado.
        jdbc.getJdbcTemplate().execute("set constraints all deferred");

        int deletedRows = jdbc.update("""
                delete from role_permission where role_id in (select id from access_role where company_id = :company)
                """, company);
        for (String table : deletionOrder()) {
            deletedRows += jdbc.update("delete from " + table + " where company_id = :company", company);
        }
        int auditEvents = anonymizeAudit(due.companyId());
        int users = anonymizeUsers(due.companyId());
        jdbc.update("update company set active = false, logo = null, updated_at = now() where id = :company", company);
        jdbc.update("""
                insert into company_data_purge(company_id, subscription_id, ended_on, purged_at, deleted_rows, anonymized_users)
                values (:company, :subscription, :endedOn, :now, :rows, :users)
                """, Map.of("company", due.companyId(), "subscription", due.subscriptionId(), "endedOn", due.endedOn(),
                "now", java.sql.Timestamp.from(clock.instant()), "rows", deletedRows, "users", users));
        audit.recordSystemAction(due.companyId(), AuditModule.PLATFORM, AuditAction.DEACTIVATE,
                "CompanyDataPurge", due.companyId(), null,
                Map.of("endedOn", due.endedOn().toString(), "retentionDays", String.valueOf(retention.retentionDays()),
                        "deletedRows", String.valueOf(deletedRows), "anonymizedUsers", String.valueOf(users),
                        "anonymizedAuditEvents", String.valueOf(auditEvents)),
                Map.of("origin", "company-data-purge"));
        return true;
    }

    /** Módulos da auditoria que registram a relação comercial com o Canteiro: o conteúdo fica como prova. */
    public static final Set<String> RETAINED_AUDIT_MODULES = Set.of("PLATFORM", "COMPANY");

    /** Guarda mínima do IP, data e hora de cada entrada no sistema (Marco Civil da Internet, art. 15). */
    static final int ACCESS_RECORD_MONTHS = 6;

    private static final String ACCESS_RECORD = "module = 'SECURITY' and action = 'LOGIN'";

    private java.sql.Timestamp accessRecordCutoff() {
        return java.sql.Timestamp.from(clock.instant().atZone(java.time.ZoneOffset.UTC).minusMonths(ACCESS_RECORD_MONTHS).toInstant());
    }

    /** Empresas já excluídas: o IP das entradas sai quando completa o prazo legal. */
    private void eraseExpiredAccessRecords() {
        jdbc.queryForObject("select set_config('canteiro.tenant_purge', 'on', true)", Map.of(), String.class);
        jdbc.update("update audit_event set metadata = '{}'::jsonb where " + ACCESS_RECORD
                + " and metadata <> '{}'::jsonb and occurred_at < :cutoff"
                + " and company_id in (select company_id from company_data_purge)", Map.of("cutoff", accessRecordCutoff()));
    }

    /** Usuários que pertencem só a esta empresa (não são da plataforma nem de outra empresa). */
    private static final String EXCLUSIVE_USERS = """
            select cu.user_id from company_user cu join app_user u on u.id = cu.user_id
            where cu.company_id = :company and u.user_type = 'COMPANY'
              and not exists (select from company_user other where other.user_id = cu.user_id and other.company_id <> :company)
              and not exists (select from platform_user p where p.user_id = cu.user_id)
            """;

    /**
     * A auditoria fica (quem, o quê, módulo e quando), sem o conteúdo: dados antes e depois, nomes, referências e
     * resumos saem. Nos módulos da relação comercial só sai o nome dos usuários anonimizados. A V131 só permite
     * esvaziar esses campos, nunca apagar o registro ou trocar autor, ação ou data. O IP das entradas dos últimos
     * seis meses fica até completar o prazo legal (ver {@link #eraseExpiredAccessRecords()}).
     */
    private int anonymizeAudit(UUID companyId) {
        Map<String, Object> params = Map.of("company", companyId, "retained", RETAINED_AUDIT_MODULES,
                "cutoff", accessRecordCutoff());
        int events = jdbc.update("""
                update audit_event set before_data = null, after_data = null,
                    metadata = case when %s and occurred_at >= :cutoff then metadata else '{}'::jsonb end,
                    entity_display_name = null, entity_display_reference = null, event_summary = null,
                    actor_display_name = case when actor_type = 'COMPANY_USER' then null else actor_display_name end
                where company_id = :company and module not in (:retained)
                """.formatted(ACCESS_RECORD), params);
        jdbc.update("update audit_event set actor_display_name = null where actor_display_name is not null"
                + " and actor_user_id in (" + EXCLUSIVE_USERS + ")", params);
        return events;
    }

    /** Usuários só desta empresa: sem acesso, sem sessões e sem e-mail ou nome identificáveis. */
    private int anonymizeUsers(UUID companyId) {
        Map<String, Object> company = Map.of("company", companyId);
        String exclusive = EXCLUSIVE_USERS;
        for (String table : List.of("refresh_token", "account_activation_token", "password_reset_token")) {
            jdbc.update("delete from " + table + " where user_id in (" + exclusive + ")", company);
        }
        return jdbc.update("""
                update app_user set email = 'removido-' || id || '@removido.invalid', display_name = null,
                    status = 'INACTIVE', password_hash = '!excluido', password_changed_at = now(), updated_at = now()
                where id in (""" + exclusive + ")", company);
    }

    private List<UUID> pendingFiles() {
        return jdbc.queryForList("select company_id from company_data_purge where files_deleted_at is null order by purged_at",
                Map.of(), UUID.class);
    }

    void deleteFiles(UUID companyId) {
        int files = 0;
        for (String prefix : filePrefixes(companyId)) files += storage.deleteByPrefix(prefix);
        StorageProvider aso = asoStorage.getIfAvailable();
        if (aso != null && aso != storage) files += aso.deleteByPrefix("companies/" + companyId + "/");
        jdbc.update("update company_data_purge set files_deleted_at = :now, deleted_files = :files where company_id = :company",
                Map.of("now", java.sql.Timestamp.from(clock.instant()), "files", files, "company", companyId));
    }

    /** Tabelas da empresa a apagar, filhas antes das mães, pelas chaves estrangeiras do banco. */
    public List<String> deletionOrder() {
        Set<String> tables = new TreeSet<>(jdbc.queryForList("""
                select table_name from information_schema.columns
                where table_schema = current_schema() and column_name = 'company_id'
                  and table_name in (select table_name from information_schema.tables
                                     where table_schema = current_schema() and table_type = 'BASE TABLE')
                """, Map.of(), String.class));
        tables.removeAll(RETAINED_TABLES);
        Map<String, Set<String>> children = new HashMap<>();
        jdbc.query("""
                select c.conrelid::regclass::text as child, c.confrelid::regclass::text as parent
                from pg_constraint c where c.contype = 'f' and c.conrelid <> c.confrelid and not c.condeferrable
                """, rs -> {
            String child = rs.getString("child");
            String parent = rs.getString("parent");
            if (tables.contains(child) && tables.contains(parent)) {
                children.computeIfAbsent(parent, k -> new HashSet<>()).add(child);
            }
        });
        // Kahn invertido: uma tabela só sai quando nenhuma filha restante aponta para ela.
        Map<String, Integer> pendingChildren = new HashMap<>();
        for (String table : tables) pendingChildren.put(table, children.getOrDefault(table, Set.of()).size());
        Map<String, Set<String>> parents = new HashMap<>();
        children.forEach((parent, kids) -> kids.forEach(kid -> parents.computeIfAbsent(kid, k -> new HashSet<>()).add(parent)));
        ArrayDeque<String> ready = new ArrayDeque<>(new TreeSet<>(tables.stream().filter(t -> pendingChildren.get(t) == 0).toList()));
        Set<String> order = new LinkedHashSet<>();
        while (!ready.isEmpty()) {
            String table = ready.poll();
            order.add(table);
            for (String parent : new TreeSet<>(parents.getOrDefault(table, Set.of()))) {
                if (pendingChildren.merge(parent, -1, Integer::sum) == 0) ready.add(parent);
            }
        }
        if (order.size() != tables.size()) {
            List<String> cycle = new ArrayList<>(tables);
            cycle.removeAll(order);
            throw new IllegalStateException("Chaves estrangeiras em ciclo impedem apagar: " + cycle);
        }
        return List.copyOf(order);
    }
}
