package com.renovar.canteiro.io.notifications.infrastructure;

import com.renovar.canteiro.io.notifications.domain.Deadline;
import com.renovar.canteiro.io.notifications.domain.DeadlineSource;
import com.renovar.canteiro.io.notifications.domain.NoticeKind;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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

    private final JdbcClient jdbc;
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
        return result;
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
