package com.renovar.canteiro.io.employees.infrastructure.persistence;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Scope;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Status;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@Profile({"aso-synthetic & !aso-local", "aso-local & !aso-synthetic"})
@RequiredArgsConstructor
public class JdbcEmployeeComplianceAttachmentRepository implements EmployeeComplianceAttachmentRepository {
    private final JdbcTemplate jdbc;

    @Override
    public boolean lockRecord(Scope scope) {
        return !jdbc.queryForList("""
                SELECT id FROM employee_compliance_record
                WHERE company_id = ? AND employee_id = ? AND id = ? AND category = ?
                FOR UPDATE
                """, UUID.class, scope.companyId(), scope.employeeId(), scope.recordId(), scope.kind().category.name()).isEmpty();
    }

    @Override
    public Optional<EmployeeComplianceAttachment> find(Scope scope) {
        return jdbc.query("""
                SELECT id, content_type, size_bytes, status, uploaded_at FROM %s
                WHERE company_id = ? AND employee_id = ? AND record_id = ?
                """.formatted(table(scope)), (rs, row) -> new EmployeeComplianceAttachment(rs.getObject("id", UUID.class), rs.getString("content_type"),
                rs.getInt("size_bytes"), Status.valueOf(rs.getString("status")), rs.getTimestamp("uploaded_at").toInstant()),
                scope.companyId(), scope.employeeId(), scope.recordId()).stream().findFirst();
    }

    @Override
    public void insert(Scope scope, EmployeeComplianceAttachment attachment) {
        jdbc.update("""
                INSERT INTO %s (id, company_id, employee_id, record_id, content_type,
                    size_bytes, status, uploaded_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.formatted(table(scope)), attachment.id(), scope.companyId(), scope.employeeId(), scope.recordId(), attachment.contentType(),
                attachment.sizeBytes(), attachment.status().name(), java.sql.Timestamp.from(attachment.uploadedAt()));
    }

    @Override
    public void updateStatus(Scope scope, Status status) {
        jdbc.update("""
                UPDATE %s SET status = ?
                WHERE company_id = ? AND employee_id = ? AND record_id = ?
                """.formatted(table(scope)), status.name(), scope.companyId(), scope.employeeId(), scope.recordId());
    }

    private static String table(Scope scope) {
        return switch (scope.kind()) {
            case ASO -> "employee_aso_attachment";
            case CERTIFICATE -> "employee_training_certificate";
            case OCCUPATIONAL_EXAM -> "employee_occupational_exam_attachment";
        };
    }
}
