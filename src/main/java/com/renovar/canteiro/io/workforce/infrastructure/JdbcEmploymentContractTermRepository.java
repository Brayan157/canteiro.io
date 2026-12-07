package com.renovar.canteiro.io.workforce.infrastructure;

import com.renovar.canteiro.io.workforce.domain.EmployeeEmployment;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTermRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcEmploymentContractTermRepository implements EmploymentContractTermRepository {
    private final JdbcClient jdbc;
    private static final RowMapper<EmploymentContractTerm> TERM = (row, index) -> new EmploymentContractTerm(
            row.getLong("employment_version"), EmploymentContractTerm.Operation.valueOf(row.getString("operation")),
            EmploymentContractTerm.ContractType.valueOf(row.getString("contract_type")),
            row.getObject("planned_end_on", LocalDate.class), row.getObject("recorded_by_user_id", UUID.class),
            row.getObject("recorded_at", OffsetDateTime.class).toInstant());
    private static final String TERMS = """
            SELECT employment_version, operation, contract_type, planned_end_on, recorded_by_user_id, recorded_at
            FROM employee_employment_term
            WHERE company_id = :company AND employment_id = :employment
            """;

    @Override
    public List<EmploymentContractTerm> history(UUID companyId, UUID employmentId, int offset, int limit) {
        return query(companyId, employmentId, "ORDER BY employment_version DESC LIMIT :limit OFFSET :offset")
                .param("offset", offset).param("limit", limit).query(TERM).list();
    }

    @Override
    public Optional<EmploymentContractTerm> findVersion(UUID companyId, UUID employmentId, long version) {
        return query(companyId, employmentId, "AND employment_version = :version")
                .param("version", version).query(TERM).optional();
    }

    @Override
    public Optional<EmploymentContractTerm> findOperation(UUID companyId, UUID employmentId, UUID operationId) {
        return query(companyId, employmentId, "AND operation_id = :operationId")
                .param("operationId", operationId).query(TERM).optional();
    }

    private JdbcClient.StatementSpec query(UUID companyId, UUID employmentId, String clause) {
        return jdbc.sql(TERMS + clause).param("company", companyId).param("employment", employmentId);
    }

    @Override
    public boolean advanceVersion(UUID companyId, UUID employmentId, long expectedVersion) {
        return jdbc.sql("""
                UPDATE employee_employment SET version = version + 1
                WHERE company_id = :company AND id = :employment AND version = :version
                """).param("company", companyId).param("employment", employmentId)
                .param("version", expectedVersion).update() == 1;
    }

    @Override
    public void append(UUID companyId, EmployeeEmployment employment, EmploymentContractTerm term, UUID operationId) {
        jdbc.sql("""
                INSERT INTO employee_employment_term (company_id, employee_id, employment_id, employment_version,
                    operation, contract_type, planned_end_on, recorded_by_user_id, recorded_at, operation_id)
                VALUES (:company, :employee, :employment, :version, :operation, :type, :end, :actor, :recordedAt, :operationId)
                """).param("company", companyId).param("employee", employment.employeeId()).param("employment", employment.id())
                .param("version", term.employmentVersion()).param("operation", term.operation().name())
                .param("type", term.contractType().name()).param("end", term.plannedEndOn())
                .param("actor", term.recordedByUserId()).param("recordedAt", term.recordedAt().atOffset(ZoneOffset.UTC))
                .param("operationId", operationId).update();
    }
}
