package com.renovar.canteiro.io.reporting.infrastructure;

import com.renovar.canteiro.io.reporting.domain.WorkManagerialResultRepository;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
class JdbcWorkManagerialResultRepository implements WorkManagerialResultRepository {
    private static final String TOTALS = """
            SELECT contract_id, service_id, kind, sum(amount) AS amount
            FROM facts GROUP BY contract_id, service_id, kind
            """;
    private static final String PROJECTED_FACTS = """
            WITH facts AS (
                SELECT a.contract_id, a.contract_service_id AS service_id, 'BILLED' AS kind, a.allocated_amount AS amount,
                    (i.created_at AT TIME ZONE :zone)::date AS date
                FROM contract c
                JOIN billing_installment i ON i.company_id = c.company_id AND i.contract_id = c.id
                JOIN billing_allocation a ON a.company_id = i.company_id AND a.contract_id = i.contract_id
                    AND a.billing_installment_id = i.id
                WHERE c.company_id = :company AND c.work_id = :work AND c.currency = :currency
                    AND a.status = 'ACTIVE' AND i.status NOT IN ('DRAFT', 'CANCELLED')
                UNION ALL
                SELECT p.contract_id, NULL::uuid,
                    CASE WHEN p.status = 'RENEGOTIATED' THEN 'UNCERTAIN_EXPENSE' ELSE 'WORK_EXPENSE' END,
                    p.original_amount, (p.created_at AT TIME ZONE :zone)::date
                FROM payable p
                WHERE p.company_id = :company AND p.work_id = :work AND p.financial_scope = 'WORK'
                    AND p.currency = :currency AND p.tax_obligation_id IS NULL
                    AND p.status NOT IN ('DRAFT', 'CANCELLED')
                UNION ALL
                SELECT t.contract_id, NULL::uuid,
                    CASE t.treatment WHEN 'WITHHELD_BY_CUSTOMER' THEN 'WITHHELD_TAX'
                         WHEN 'INFORMATIONAL' THEN 'INFORMATIONAL_TAX' ELSE 'TAX' END,
                    t.amount, (t.created_at AT TIME ZONE :zone)::date
                FROM tax_obligation t JOIN contract c ON c.company_id = t.company_id AND c.id = t.contract_id
                WHERE t.company_id = :company AND c.work_id = :work AND c.currency = :currency
                    AND t.status = 'REGISTERED' AND t.treatment IN ('PAYABLE_BY_COMPANY', 'WITHHELD_BY_CUSTOMER', 'INFORMATIONAL')
            )
            """;
    private static final String CASH_SOURCES = """
            WITH receipts AS (
                SELECT s.id, s.company_id, s.contract_id, s.amount, s.received_on AS date
                FROM receivable_settlement s
                JOIN receivable r ON r.id = s.receivable_id AND r.company_id = s.company_id AND r.contract_id = s.contract_id
                JOIN billing_installment b ON b.id = r.billing_installment_id
                    AND b.company_id = r.company_id AND b.contract_id = r.contract_id
                JOIN contract c ON c.company_id = r.company_id AND c.id = r.contract_id
                WHERE s.company_id = :company AND c.work_id = :work AND c.currency = :currency
                    AND s.status = 'CONFIRMED'
            ), payments AS (
                SELECT p.contract_id, s.amount, s.effective_on AS date
                FROM payable_settlement s
                JOIN payable p ON p.id = s.payable_id AND p.company_id = s.company_id
                WHERE s.company_id = :company AND p.work_id = :work AND p.financial_scope = 'WORK'
                    AND p.currency = :currency
            )
            """;
    private final JdbcClient jdbc;
    private final BusinessCalendar calendar;

    @Override
    public boolean containsTarget(UUID company, UUID work, UUID contract, UUID service) {
        return jdbc.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM contract c
                    WHERE c.company_id = :company AND c.work_id = :work AND c.id = :contract
                      AND (CAST(:service AS UUID) IS NULL OR EXISTS (
                          SELECT 1 FROM contract_service s
                          WHERE s.company_id = c.company_id AND s.contract_id = c.id AND s.id = :service))
                )
                """).param("company", company).param("work", work).param("contract", contract)
                .param("service", service, Types.OTHER).query(Boolean.class).single();
    }

    @Override
    public DiaryDays diaryDays(UUID company, UUID work, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT count(*) AS closed, count(r.no_execution_reason) AS without_execution
                FROM work_diary d
                JOIN work_diary_revision r ON r.company_id = d.company_id AND r.work_id = d.work_id
                    AND r.diary_id = d.id AND r.revision = d.current_revision
                WHERE d.company_id = :company AND d.work_id = :work AND d.performed_on BETWEEN :from AND :to
                    AND r.closed
                """).param("company", company).param("work", work).param("from", from).param("to", to)
                .query((row, index) -> new DiaryDays(row.getLong("closed"), row.getLong("without_execution"))).single();
    }

    @Override
    public List<LaborMinutes> laborMinutes(UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT c.id AS contract_id, e.contract_service_id AS service_id, sum(e.minutes) AS minutes
                FROM work_time_effective e
                LEFT JOIN contract_service s ON s.company_id = e.company_id AND s.id = e.contract_service_id
                LEFT JOIN contract c ON c.company_id = s.company_id AND c.id = s.contract_id AND c.work_id = e.work_id
                WHERE e.company_id = :company AND e.work_id = :work AND e.performed_on BETWEEN :from AND :to
                    AND (e.contract_service_id IS NULL OR c.currency = :currency)
                GROUP BY c.id, e.contract_service_id
                """).param("company", company).param("work", work).param("currency", currency.name())
                .param("from", from).param("to", to)
                .query((row, index) -> new LaborMinutes(row.getObject("contract_id", UUID.class),
                        row.getObject("service_id", UUID.class), row.getLong("minutes"))).list();
    }

    @Override
    public List<Fact> projected(UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to) {
        return totals(PROJECTED_FACTS + """
                SELECT contract_id, service_id, kind, sum(amount) AS amount FROM facts
                WHERE date BETWEEN :from AND :to GROUP BY contract_id, service_id, kind
                """, company, work, currency, from, to);
    }

    @Override
    public List<Fact> recordedCash(UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to) {
        return totals(CASH_SOURCES + """
                , relevant_receipts AS (
                    SELECT id, company_id, contract_id, amount FROM receipts WHERE date BETWEEN :from AND :to
                ), exact_lines AS (
                    SELECT r.id AS settlement_id, r.contract_id, a.contract_service_id AS service_id, l.amount,
                        sum(l.amount) OVER (PARTITION BY r.id) = r.amount
                        AND bool_and(a.contract_service_id IS NOT NULL AND sign(l.amount) = sign(r.amount))
                            OVER (PARTITION BY r.id) AS fully_attributed
                    FROM relevant_receipts r
                    JOIN invoice_settlement_line l ON l.company_id = r.company_id AND l.contract_id = r.contract_id
                        AND l.settlement_id = r.id
                    JOIN billing_allocation a ON a.company_id = r.company_id AND a.contract_id = r.contract_id
                        AND a.id = l.billing_allocation_id
                ), facts AS (
                    SELECT contract_id, service_id, 'RECEIVED' AS kind, amount
                    FROM exact_lines WHERE fully_attributed
                    UNION ALL
                    SELECT r.contract_id, NULL::uuid, 'RECEIVED', r.amount
                    FROM relevant_receipts r WHERE NOT EXISTS (
                        SELECT 1 FROM exact_lines l WHERE l.settlement_id = r.id AND l.fully_attributed)
                    UNION ALL
                    SELECT contract_id, NULL::uuid, 'PAID', amount FROM payments WHERE date BETWEEN :from AND :to
                )
                """ + TOTALS, company, work, currency, from, to);
    }

    @Override
    public LocalDate periodStart(UUID company, UUID work, CurrencyCode currency, LocalDate to,
                                 boolean projected, boolean cash, boolean diary) {
        LocalDate start = to;
        if (projected) {
            LocalDate first = earliest(PROJECTED_FACTS + "SELECT min(date) FROM facts WHERE date <= :to", company, work, currency, to);
            if (first != null && first.isBefore(start)) start = first;
        }
        if (cash) {
            LocalDate first = earliest(CASH_SOURCES + """
                    SELECT min(date) FROM (
                        SELECT date FROM receipts WHERE date <= :to
                        UNION ALL SELECT date FROM payments WHERE date <= :to
                    ) AS cash_dates
                    """, company, work, currency, to);
            if (first != null && first.isBefore(start)) start = first;
        }
        if (diary) {
            LocalDate first = earliest("""
                    SELECT min(date) FROM (
                        SELECT e.performed_on AS date FROM work_time_effective e
                        LEFT JOIN contract_service s ON s.company_id = e.company_id AND s.id = e.contract_service_id
                        LEFT JOIN contract c ON c.company_id = s.company_id AND c.id = s.contract_id AND c.work_id = e.work_id
                        WHERE e.company_id = :company AND e.work_id = :work AND e.performed_on <= :to
                            AND (e.contract_service_id IS NULL OR c.currency = :currency)
                        UNION ALL
                        SELECT d.performed_on FROM work_diary d
                        JOIN work_diary_revision r ON r.company_id = d.company_id AND r.work_id = d.work_id
                            AND r.diary_id = d.id AND r.revision = d.current_revision
                        WHERE d.company_id = :company AND d.work_id = :work AND d.performed_on <= :to
                            AND r.closed AND r.no_execution_reason IS NOT NULL
                    ) AS diary_dates
                    """, company, work, currency, to);
            if (first != null && first.isBefore(start)) start = first;
        }
        return start;
    }

    private LocalDate earliest(String query, UUID company, UUID work, CurrencyCode currency, LocalDate to) {
        return jdbc.sql(query).param("company", company).param("work", work).param("currency", currency.name())
                .param("zone", calendar.zone(company).getId()).param("to", to)
                .query((row, index) -> row.getObject(1, LocalDate.class)).optional().orElse(null);
    }

    private List<Fact> totals(String query, UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to) {
        return jdbc.sql(query).param("company", company).param("work", work).param("currency", currency.name())
                .param("zone", calendar.zone(company).getId())
                .param("from", from).param("to", to).query((row, index) -> new Fact(row.getObject("contract_id", UUID.class),
                        row.getObject("service_id", UUID.class), Kind.valueOf(row.getString("kind")),
                        row.getBigDecimal("amount"))).list();
    }
}
