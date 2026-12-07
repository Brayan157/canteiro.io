package com.renovar.canteiro.io.employees.infrastructure.persistence;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.Category;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.ExamType;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.HistoryScope;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcEmployeeComplianceRepository implements EmployeeComplianceRepository {
    private final JdbcClient jdbc;

    private static final String SELECT_SCOPED = """
            SELECT id, title, issuer, exam_type, recorded_on, valid_until, inactive_at, renews_record_id
            FROM employee_compliance_record
            WHERE company_id = :company AND employee_id = :employee AND category = :category
            """;

    @Override
    public List<EmployeeComplianceRecord> list(UUID company, UUID employee, Category category, HistoryScope scope,
                                               int offset, int limit) {
        String criterion = switch (scope) {
            case ALL -> "";
            case CURRENT -> "AND inactive_at IS NULL\n";
            case HISTORY -> "AND inactive_at IS NOT NULL\n";
        };
        return scoped(SELECT_SCOPED + criterion + "ORDER BY recorded_on DESC, id DESC LIMIT :limit OFFSET :offset",
                company, employee, category).param("limit", limit).param("offset", offset)
                .query(this::mapRecord).list();
    }

    @Override
    public void lockTrainingHistory(UUID company, UUID employee) {
        jdbc.sql("""
                SELECT id FROM employee
                WHERE company_id = :company AND id = :employee FOR NO KEY UPDATE
                """).param("company", company).param("employee", employee).query(UUID.class).single();
    }

    @Override
    public Optional<EmployeeComplianceRecord> lockRecord(UUID company, UUID employee, Category category, UUID id) {
        return scoped(SELECT_SCOPED + "AND id = :id FOR UPDATE", company, employee, category)
                .param("id", id).query(this::mapRecord).optional();
    }

    @Override
    public Optional<EmployeeComplianceRecord> findTrainingRenewal(UUID company, UUID employee, UUID previousId) {
        return scoped(SELECT_SCOPED + "AND renews_record_id = :id", company, employee, Category.TRAINING)
                .param("id", previousId).query(this::mapRecord).optional();
    }

    @Override
    public void insert(UUID company, UUID employee, Category category, EmployeeComplianceRecord record) {
        scoped("""
                INSERT INTO employee_compliance_record
                  (id, company_id, employee_id, category, title, issuer, exam_type, recorded_on, valid_until, renews_record_id)
                VALUES (:id, :company, :employee, :category, :title, :issuer, :examType, :recordedOn, :validUntil, :renewsId)
                """, company, employee, category)
                .param("id", record.id()).param("title", record.title()).param("issuer", record.issuer())
                .param("examType", record.examType() == null ? null : record.examType().name())
                .param("recordedOn", record.recordedOn()).param("validUntil", record.validUntil())
                .param("renewsId", record.renewsRecordId()).update();
    }

    @Override
    public void correct(UUID company, UUID employee, Category category, EmployeeComplianceRecord record) {
        scoped("""
                UPDATE employee_compliance_record
                SET title = :title, issuer = :issuer, exam_type = :examType,
                    recorded_on = :recordedOn, valid_until = :validUntil
                WHERE company_id = :company AND employee_id = :employee AND category = :category AND id = :id
                """, company, employee, category)
                .param("id", record.id()).param("title", record.title()).param("issuer", record.issuer())
                .param("examType", record.examType() == null ? null : record.examType().name())
                .param("recordedOn", record.recordedOn()).param("validUntil", record.validUntil()).update();
    }

    @Override
    public boolean inactivate(UUID company, UUID employee, Category category, UUID id) {
        return scoped("""
                UPDATE employee_compliance_record SET inactive_at = CURRENT_TIMESTAMP
                WHERE company_id = :company AND employee_id = :employee AND category = :category
                  AND id = :id AND inactive_at IS NULL
                """, company, employee, category).param("id", id).update() == 1;
    }

    @Override
    public boolean exists(UUID company, UUID employee, Category category, UUID id) {
        return scoped("""
                SELECT EXISTS (SELECT 1 FROM employee_compliance_record
                WHERE company_id = :company AND employee_id = :employee AND category = :category AND id = :id)
                """, company, employee, category).param("id", id).query(Boolean.class).single();
    }

    private JdbcClient.StatementSpec scoped(String sql, UUID company, UUID employee, Category category) {
        return jdbc.sql(sql).param("company", company).param("employee", employee).param("category", category.name());
    }

    private EmployeeComplianceRecord mapRecord(ResultSet row, int index) throws SQLException {
        String exam = row.getString("exam_type");
        OffsetDateTime inactive = row.getObject("inactive_at", OffsetDateTime.class);
        return new EmployeeComplianceRecord(row.getObject("id", UUID.class), row.getString("title"),
                row.getString("issuer"), exam == null ? null : ExamType.valueOf(exam),
                row.getObject("recorded_on", LocalDate.class), row.getObject("valid_until", LocalDate.class),
                inactive == null ? null : inactive.toInstant(), row.getObject("renews_record_id", UUID.class));
    }
}
