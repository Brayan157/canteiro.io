package com.renovar.canteiro.io.workforce.infrastructure;

import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.workforce.domain.EmployeeEmployment;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm.ContractType;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriod;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriodRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcEmploymentPeriodRepository implements EmploymentPeriodRepository {
    private static final String SCOPE = " WHERE company_id = :company AND employment_id = :employment AND kind = :kind ";
    private static final RowMapper<EmploymentPeriod> PERIOD = (row, index) -> new EmploymentPeriod(
            row.getObject("period_id", UUID.class), row.getLong("version"), Kind.valueOf(row.getString("kind")),
            ChangeOperation.valueOf(row.getString("operation")), row.getObject("started_on", LocalDate.class),
            row.getObject("planned_end_on", LocalDate.class), row.getString("reason"),
            row.getObject("recorded_by_user_id", UUID.class), row.getObject("recorded_at", OffsetDateTime.class).toInstant());
    private final JdbcClient jdbc;

    @Override
    public Optional<EmploymentPeriod> current(UUID company, UUID employment, Kind kind, UUID period) {
        return scoped("SELECT * FROM employee_employment_period_current" + SCOPE + "AND period_id = :period",
                company, employment, kind).param("period", period).query(PERIOD).optional();
    }

    @Override
    public Optional<EmploymentPeriod> revision(UUID company, UUID employment, Kind kind, UUID period, long version) {
        return scoped("SELECT * FROM employee_employment_period_revision" + SCOPE
                + "AND period_id = :period AND version = :version", company, employment, kind)
                .param("period", period).param("version", version).query(PERIOD).optional();
    }

    @Override
    public List<EmploymentPeriod> list(UUID company, UUID employment, Kind kind, UUID period, int offset, int limit) {
        var statement = period == null
                ? scoped("SELECT * FROM employee_employment_period_current" + SCOPE
                        + "ORDER BY started_on DESC, period_id LIMIT :limit OFFSET :offset", company, employment, kind)
                : scoped("SELECT * FROM employee_employment_period_revision" + SCOPE
                        + "AND period_id = :period ORDER BY version DESC LIMIT :limit OFFSET :offset",
                        company, employment, kind).param("period", period);
        return statement.param("offset", offset).param("limit", limit).query(PERIOD).list();
    }

    @Override
    public void append(UUID company, EmployeeEmployment employment, EmploymentPeriod period) {
        jdbc.sql("""
                INSERT INTO employee_employment_period_revision (company_id, employee_id, employment_id, kind,
                    period_id, version, operation, started_on, planned_end_on, reason, recorded_by_user_id, recorded_at)
                VALUES (:company, :employee, :employment, :kind, :period, :version, :operation, :start, :end,
                    :reason, :actor, :recordedAt)
                """).param("company", company).param("employee", employment.employeeId()).param("employment", employment.id())
                .param("kind", period.kind().name()).param("period", period.id()).param("version", period.version())
                .param("operation", period.operation().name()).param("start", period.startedOn()).param("end", period.plannedEndOn())
                .param("reason", period.reason()).param("actor", period.recordedByUserId())
                .param("recordedAt", period.recordedAt().atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public boolean conflicts(UUID company, UUID employment, Kind kind, UUID period, LocalDate start, LocalDate end) {
        return scoped("SELECT EXISTS (SELECT 1 FROM employee_employment_period_current" + SCOPE + """
                AND period_id <> :period AND operation <> 'CANCEL'
                AND (kind = 'NOTICE_PERIOD' OR (started_on <= :end AND planned_end_on >= :start)))
                """, company, employment, kind).param("period", period).param("start", start).param("end", end)
                .query(Boolean.class).single();
    }

    @Override
    public boolean preventsEnding(UUID company, UUID employment, LocalDate endedOn) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM employee_employment_period_current
                    WHERE company_id = :company AND employment_id = :employment AND operation <> 'CANCEL'
                    AND (kind = 'VACATION' AND planned_end_on > :end OR kind = 'NOTICE_PERIOD' AND started_on > :end))
                """).param("company", company).param("employment", employment).param("end", endedOn)
                .query(Boolean.class).single();
    }

    @Override
    public List<Deadline> deadlines(UUID company, Set<Kind> kinds, LocalDate asOf, int offset, int limit) {
        return jdbc.sql("""
                WITH deadlines AS (
                    SELECT e.employee_id, e.id AS employment_id, NULL::uuid AS period_id,
                           'CONTRACT_TERM' AS kind, term.contract_type, e.started_on, term.planned_end_on
                    FROM employee_employment e
                    JOIN LATERAL (
                        SELECT contract_type, planned_end_on FROM employee_employment_term t
                        WHERE t.company_id = e.company_id AND t.employment_id = e.id
                        ORDER BY t.employment_version DESC LIMIT 1
                    ) term ON term.contract_type IN ('FIXED_TERM', 'PROBATION')
                    WHERE :showTerms AND e.company_id = :company AND e.ended_on IS NULL
                    UNION ALL
                    SELECT p.employee_id, p.employment_id, p.period_id, p.kind, NULL,
                           p.started_on, p.planned_end_on
                    FROM employee_employment_period_current p
                    JOIN employee_employment e ON e.company_id = p.company_id AND e.id = p.employment_id
                    WHERE p.company_id = :company AND e.ended_on IS NULL AND p.operation <> 'CANCEL'
                    AND (:showVacations AND p.kind = 'VACATION' AND :asOf BETWEEN p.started_on AND p.planned_end_on
                         OR :showNotices AND p.kind = 'NOTICE_PERIOD')
                )
                SELECT d.*, employee.full_name FROM deadlines d
                JOIN employee ON employee.company_id = :company AND employee.id = d.employee_id
                ORDER BY d.planned_end_on ASC NULLS LAST, d.employment_id, d.kind, d.period_id
                LIMIT :limit OFFSET :offset
                """).param("company", company).param("asOf", asOf)
                .param("showTerms", kinds.contains(Kind.CONTRACT_TERM)).param("showVacations", kinds.contains(Kind.VACATION))
                .param("showNotices", kinds.contains(Kind.NOTICE_PERIOD)).param("offset", offset).param("limit", limit)
                .query((row, index) -> {
                    String contractType = row.getString("contract_type");
                    return new Deadline(row.getObject("employee_id", UUID.class), row.getString("full_name"),
                            row.getObject("employment_id", UUID.class), row.getObject("period_id", UUID.class),
                            Kind.valueOf(row.getString("kind")), contractType == null ? null : ContractType.valueOf(contractType),
                            row.getObject("started_on", LocalDate.class), row.getObject("planned_end_on", LocalDate.class));
                }).list();
    }

    private JdbcClient.StatementSpec scoped(String sql, UUID company, UUID employment, Kind kind) {
        return jdbc.sql(sql).param("company", company).param("employment", employment).param("kind", kind.name());
    }
}
