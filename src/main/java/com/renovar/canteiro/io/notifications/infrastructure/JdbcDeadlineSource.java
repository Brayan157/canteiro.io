package com.renovar.canteiro.io.notifications.infrastructure;

import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.measurements.infrastructure.persistence.MeasurementCompositionEligibilitySql;
import com.renovar.canteiro.io.notifications.domain.Deadline;
import com.renovar.canteiro.io.notifications.domain.DeadlineSource;
import com.renovar.canteiro.io.notifications.domain.NoticeKind;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcDeadlineSource implements DeadlineSource {
    /** Maior antecedência (30 dias) mais o fim de semana adiantado na sexta. */
    private static final int HORIZON_DAYS = 30 + NoticeKind.WEEKEND_DAYS;

    private static final String CONTRACT_END = """
            SELECT CASE term.contract_type WHEN 'PROBATION' THEN 'PROBATION_END' ELSE 'FIXED_TERM_END' END AS kind,
                   job.id AS source_id, term.planned_end_on AS due_on, e.id AS target_id, e.full_name AS subject,
                   NULL AS detail, e.user_id AS subject_user_id
            FROM employee_employment job
            JOIN employee e ON e.id = job.employee_id AND e.company_id = job.company_id AND e.active
            JOIN LATERAL (
                SELECT contract_type, planned_end_on FROM employee_employment_term t
                WHERE t.company_id = job.company_id AND t.employment_id = job.id
                ORDER BY t.employment_version DESC LIMIT 1
            ) term ON term.contract_type IN ('PROBATION', 'FIXED_TERM')
            WHERE job.company_id = :company AND job.ended_on IS NULL AND term.planned_end_on <= :through
            """;

    private static final String VACATION = """
            SELECT moment.kind, p.period_id AS source_id, moment.due_on, e.id AS target_id, e.full_name AS subject,
                   NULL AS detail, e.user_id AS subject_user_id
            FROM employee_employment_period_current p
            JOIN employee_employment job ON job.id = p.employment_id AND job.company_id = p.company_id AND job.ended_on IS NULL
            JOIN employee e ON e.id = p.employee_id AND e.company_id = p.company_id AND e.active
            CROSS JOIN LATERAL (VALUES ('VACATION_START', p.started_on), ('VACATION_RETURN', p.planned_end_on + 1))
                AS moment (kind, due_on)
            WHERE p.company_id = :company AND p.kind = 'VACATION' AND p.operation <> 'CANCEL'
              AND moment.due_on BETWEEN :today AND :through
            """;

    /** Um ASO novo não encerra o anterior: vale o mais recente. Curso e exame, o mais recente de mesmo nome. */
    private static final String COMPLIANCE = """
            SELECT latest.category || '_EXPIRY' AS kind, latest.id AS source_id, latest.valid_until AS due_on,
                   e.id AS target_id, e.full_name AS subject, latest.title AS detail, e.user_id AS subject_user_id
            FROM (
                SELECT DISTINCT ON (r.employee_id, r.category, lower(btrim(r.title)))
                       r.id, r.employee_id, r.category, r.title, r.valid_until
                FROM employee_compliance_record r
                WHERE r.company_id = :company AND r.inactive_at IS NULL AND r.category IN (:categories)
                ORDER BY r.employee_id, r.category, lower(btrim(r.title)), r.recorded_on DESC, r.recorded_at DESC, r.id
            ) latest
            JOIN employee e ON e.id = latest.employee_id AND e.company_id = :company AND e.active
            WHERE latest.valid_until <= :through
              AND (EXISTS (SELECT 1 FROM employee_employment job WHERE job.company_id = :company
                           AND job.employee_id = e.id AND job.ended_on IS NULL)
                   OR NOT EXISTS (SELECT 1 FROM employee_employment job WHERE job.company_id = :company
                                  AND job.employee_id = e.id))
            """;

    /** Nessas situações o título sempre tem saldo a pagar. */
    private static final String PAYABLE = """
            SELECT 'PAYABLE_DUE' AS kind, p.id AS source_id, p.due_on, p.id AS target_id,
                   COALESCE(s.name, p.description, 'Conta sem fornecedor') AS subject, p.reference AS detail,
                   NULL::uuid AS subject_user_id
            FROM payable p LEFT JOIN supplier s ON s.id = p.supplier_id AND s.company_id = p.company_id
            WHERE p.company_id = :company AND p.status IN ('OPEN', 'OVERDUE', 'PARTIALLY_PAID') AND p.due_on <= :through
            """;

    /** Lista de aprovações da empresa. O nome de quem pediu segue a tela de aprovações. */
    private static final String APPROVAL = """
            SELECT r.id, r.module, (r.created_at AT TIME ZONE :zone)::date AS due_on, r.requester_user_id,
                   r.proposed_data ->> 'workId' AS work_id,
                   COALESCE(NULLIF(btrim(e.full_name), ''), NULLIF(btrim(u.display_name), ''), 'Usuário da empresa') AS subject
            FROM change_request r
            JOIN app_user u ON u.id = r.requester_user_id
            LEFT JOIN employee e ON e.user_id = r.requester_user_id AND e.company_id = r.company_id
            WHERE r.company_id = :company AND r.status = 'PENDING' AND r.module NOT IN ('PLATFORM', 'SECURITY')
            """;

    /** Obras em andamento, como no quadro de conclusões previstas da Visão geral. */
    private static final String WORK = """
            SELECT 'WORK_COMPLETION' AS kind, w.id AS source_id, w.expected_completion_on AS due_on, w.id AS target_id,
                   w.name AS subject, w.reference AS detail, NULL::uuid AS subject_user_id
            FROM obra w
            WHERE w.company_id = :company AND w.status = 'ACTIVE' AND w.expected_completion_on <= :through
            """;

    /** Um aviso por versão aceita, mesmo com vários serviços a cobrar. */
    private static final String MEASUREMENT_BILLING = """
            SELECT DISTINCT 'MEASUREMENT_UNBILLED' AS kind, v.id AS source_id, v.external_acceptance_on AS due_on,
                   m.id AS target_id, m.title AS subject, m.reference AS detail, NULL::uuid AS subject_user_id
            """ + MeasurementCompositionEligibilitySql.BILLABLE_ORIGINS;

    /** Cobrança com algum serviço inteiro sem nota registrada. Nota cancelada não conta. Sem referência, serviço e vencimento a identificam. */
    private static final String INVOICE = """
            SELECT i.id, i.contract_id, (i.created_at AT TIME ZONE :zone)::date AS due_on, customer.name AS subject,
                   COALESCE(NULLIF(btrim(i.reference), ''), (
                       SELECT left(string_agg(DISTINCT s.name, ', '), 45) FROM billing_allocation b
                       JOIN contract_service s ON s.id = b.contract_service_id AND s.company_id = b.company_id
                       WHERE b.billing_installment_id = i.id AND b.company_id = i.company_id AND b.status = 'ACTIVE'
                   ) || ', vence em ' || to_char(i.due_on, 'DD/MM/YYYY')) AS detail
            FROM billing_installment i
            JOIN contract c ON c.id = i.contract_id AND c.company_id = i.company_id
            JOIN obra w ON w.id = c.work_id AND w.company_id = c.company_id
            JOIN final_customer customer ON customer.id = w.final_customer_id AND customer.company_id = w.company_id
            WHERE i.company_id = :company AND i.status = 'OPEN' AND EXISTS (
                SELECT 1 FROM billing_allocation a
                LEFT JOIN (invoice_item item JOIN invoice n ON n.id = item.invoice_id AND n.company_id = item.company_id
                    AND n.status = 'REGISTERED')
                    ON item.billing_allocation_id = a.id AND item.company_id = a.company_id AND item.status = 'REGISTERED'
                WHERE a.billing_installment_id = i.id AND a.company_id = i.company_id AND a.status = 'ACTIVE'
                  AND a.allocation_type = 'SERVICE'
                GROUP BY a.contract_service_id HAVING count(item.id) = 0)
            """;

    private static final Map<AuditModule, String> AREAS = Map.ofEntries(
            Map.entry(AuditModule.COMPANY, "Empresa"), Map.entry(AuditModule.USERS, "Usuários"),
            Map.entry(AuditModule.EMPLOYEES, "Funcionários"), Map.entry(AuditModule.VACATIONS, "Férias"),
            Map.entry(AuditModule.NOTICE_PERIODS, "Aviso prévio"), Map.entry(AuditModule.ROLES, "Papéis"),
            Map.entry(AuditModule.CUSTOMERS, "Clientes"), Map.entry(AuditModule.WORKS, "Obras"),
            Map.entry(AuditModule.WORK_DIARY, "Diário de Obra"), Map.entry(AuditModule.CONTRACTS, "Contratos"),
            Map.entry(AuditModule.SERVICES, "Serviços"), Map.entry(AuditModule.DISCOUNTS, "Descontos"),
            Map.entry(AuditModule.MEASUREMENTS, "Medições"), Map.entry(AuditModule.BILLING, "Faturamento"),
            Map.entry(AuditModule.INVOICES, "Notas fiscais"), Map.entry(AuditModule.RECEIVABLES, "Contas a receber"),
            Map.entry(AuditModule.PAYABLES, "Contas a pagar"), Map.entry(AuditModule.PPE, "EPI e almoxarifado"),
            Map.entry(AuditModule.COSTS_EXPENSES, "Custos e despesas"),
            Map.entry(AuditModule.REPORTING, "Relatórios"), Map.entry(AuditModule.AUDIT, "Auditoria"));

    private final JdbcClient jdbc;
    private final BusinessCalendar calendar;
    private final ReceivableRepository receivables;

    @Override
    public List<Deadline> open(UUID companyId, Set<NoticeTopic> topics, LocalDate today) {
        List<Deadline> result = new ArrayList<>();
        if (topics.contains(NoticeTopic.CONTRACT_END)) {
            result.addAll(read(CONTRACT_END, companyId, today));
        }
        if (topics.contains(NoticeTopic.VACATION)) {
            result.addAll(read(VACATION, companyId, today));
        }
        List<String> categories = new ArrayList<>();
        if (topics.contains(NoticeTopic.HEALTH)) {
            categories.addAll(List.of("ASO", "EXAM"));
        }
        if (topics.contains(NoticeTopic.TRAINING)) {
            categories.add("TRAINING");
        }
        if (!categories.isEmpty()) {
            result.addAll(rows(statement(COMPLIANCE, companyId, today).param("categories", categories)));
        }
        if (topics.contains(NoticeTopic.PAYABLE)) {
            result.addAll(read(PAYABLE, companyId, today));
        }
        if (topics.contains(NoticeTopic.RECEIVABLE)) {
            receivables.scanOverdueBalances(companyId, today, title -> result.add(new Deadline(NoticeKind.RECEIVABLE_OVERDUE,
                    title.receivableId(), title.dueOn(), title.receivableId(), title.payerName(), title.reference(), null)));
        }
        if (topics.contains(NoticeTopic.APPROVAL)) {
            result.addAll(approvals(companyId));
        }
        if (topics.contains(NoticeTopic.WORK)) {
            result.addAll(read(WORK, companyId, today));
        }
        if (topics.contains(NoticeTopic.MEASUREMENT_BILLING)) {
            result.addAll(rows(jdbc.sql(MEASUREMENT_BILLING).param("company", companyId)));
        }
        if (topics.contains(NoticeTopic.INVOICE)) {
            result.addAll(missingInvoices(companyId));
        }
        return result;
    }

    private List<Deadline> approvals(UUID companyId) {
        return jdbc.sql(APPROVAL).param("company", companyId).param("zone", calendar.zone(companyId).getId())
                .query((row, index) -> {
                    var module = AuditModule.valueOf(row.getString("module"));
                    String work = module == AuditModule.WORK_DIARY ? row.getString("work_id") : null;
                    UUID id = row.getObject("id", UUID.class);
                    return new Deadline(NoticeKind.APPROVAL_PENDING, id, row.getObject("due_on", LocalDate.class), id,
                            row.getString("subject"), AREAS.get(module), row.getObject("requester_user_id", UUID.class), null,
                            new Deadline.Approval(module, work == null ? null : UUID.fromString(work)));
                }).list();
    }

    private List<Deadline> missingInvoices(UUID companyId) {
        return jdbc.sql(INVOICE).param("company", companyId).param("zone", calendar.zone(companyId).getId())
                .query((row, index) -> {
                    UUID id = row.getObject("id", UUID.class);
                    return new Deadline(NoticeKind.INVOICE_MISSING, id, row.getObject("due_on", LocalDate.class), id,
                            row.getString("subject"), row.getString("detail"), null,
                            row.getObject("contract_id", UUID.class), null);
                }).list();
    }

    private List<Deadline> read(String sql, UUID companyId, LocalDate today) {
        return rows(statement(sql, companyId, today));
    }

    private JdbcClient.StatementSpec statement(String sql, UUID companyId, LocalDate today) {
        return jdbc.sql(sql).param("company", companyId).param("today", today).param("through", today.plusDays(HORIZON_DAYS));
    }

    private List<Deadline> rows(JdbcClient.StatementSpec statement) {
        return statement.query((row, index) -> new Deadline(NoticeKind.valueOf(row.getString("kind")),
                row.getObject("source_id", UUID.class), row.getObject("due_on", LocalDate.class),
                row.getObject("target_id", UUID.class), row.getString("subject"), row.getString("detail"),
                row.getObject("subject_user_id", UUID.class))).list();
    }
}
