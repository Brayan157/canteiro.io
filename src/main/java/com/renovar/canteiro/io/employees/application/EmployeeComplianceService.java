package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.Category;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.ExamType;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.HistoryScope;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRepository;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EmployeeComplianceService {
    private final EmployeeRepository employees;
    private final EmployeeComplianceRepository records;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<EmployeeComplianceRecord> list(UUID employeeId, Category category, HistoryScope scope, int offset, int limit) {
        return records.list(requireAccess(employeeId, category, false), employeeId, category, scope, offset, limit);
    }

    @Transactional
    public EmployeeComplianceRecord recordTraining(UUID employeeId, String title, String issuer,
                                                   LocalDate issuedOn, LocalDate validUntil) {
        var record = new EmployeeComplianceRecord(UUID.randomUUID(), title.trim(), optionalText(issuer), null,
                issuedOn, validUntil, null, null);
        return create(employeeId, Category.TRAINING, record);
    }

    @Transactional
    public EmployeeComplianceRecord recordAso(UUID employeeId, ExamType type, LocalDate examinedOn,
                                               LocalDate validUntil, String examName) {
        var record = new EmployeeComplianceRecord(UUID.randomUUID(), optionalText(examName), null,
                type, examinedOn, validUntil, null, null);
        return create(employeeId, Category.ASO, record);
    }

    @Transactional
    public EmployeeComplianceRecord recordOccupationalExam(UUID employeeId, String examName,
                                                           LocalDate examinedOn, LocalDate validUntil) {
        var record = new EmployeeComplianceRecord(UUID.randomUUID(), examName.strip(), null, null,
                examinedOn, validUntil, null, null);
        return create(employeeId, Category.EXAM, record);
    }

    @Transactional
    public Renewal renewTraining(UUID employeeId, UUID previousId, String title, String issuer,
                                 LocalDate issuedOn, LocalDate validUntil) {
        UUID company = requireAccess(employeeId, Category.TRAINING, true);
        records.lockTrainingHistory(company, employeeId);
        var previous = records.lockRecord(company, employeeId, Category.TRAINING, previousId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Training record"));
        String newTitle = title.trim();
        String newIssuer = optionalText(issuer);
        var existing = records.findTrainingRenewal(company, employeeId, previousId);
        if (existing.isPresent()) {
            var renewal = existing.orElseThrow();
            if (!renewal.title().equals(newTitle) || !Objects.equals(renewal.issuer(), newIssuer)
                    || !renewal.recordedOn().equals(issuedOn) || !Objects.equals(renewal.validUntil(), validUntil)) {
                throw conflict("Este treinamento já tem outra renovação.");
            }
            return new Renewal(renewal, false);
        }
        if (previous.inactiveAt() != null || previous.validUntil() == null
                || !previous.validUntil().isBefore(LocalDate.now(clock))) {
            throw conflict("Só é possível renovar um treinamento vencido.");
        }
        if (!issuedOn.isAfter(previous.recordedOn())) {
            throw new IllegalArgumentException("A renovação precisa ser depois da emissão anterior.");
        }
        var renewal = new EmployeeComplianceRecord(UUID.randomUUID(), newTitle, newIssuer, null, issuedOn,
                validUntil, null, previousId);
        validateValidity(renewal);
        records.inactivate(company, employeeId, Category.TRAINING, previousId);
        insert(company, employeeId, Category.TRAINING, renewal);
        audit.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.DEACTIVATE,
                "EmployeeComplianceRecord", previousId, null, null, null);
        return new Renewal(renewal, true);
    }

    @Transactional
    public EmployeeComplianceRecord correctTraining(UUID employeeId, UUID id, String expectedVersion,
            String title, String issuer, LocalDate issuedOn, LocalDate validUntil) {
        UUID company = requireAccess(employeeId, Category.TRAINING, true);
        records.lockTrainingHistory(company, employeeId);
        var current = requireRecord(company, employeeId, Category.TRAINING, id, expectedVersion);
        if (!issuedOn.equals(current.recordedOn())) {
            if (current.renewsRecordId() != null && !records.lockRecord(company, employeeId, Category.TRAINING,
                    current.renewsRecordId()).orElseThrow().recordedOn().isBefore(issuedOn)) {
                throw conflict("O treinamento precisa ser depois da emissão anterior.");
            }
            if (records.findTrainingRenewal(company, employeeId, id)
                    .filter(renewal -> !renewal.recordedOn().isAfter(issuedOn)).isPresent()) {
                throw conflict("O treinamento precisa ser antes da renovação.");
            }
        }
        var corrected = new EmployeeComplianceRecord(id, title.trim(), optionalText(issuer), null, issuedOn,
                validUntil, current.inactiveAt(), current.renewsRecordId());
        return saveCorrection(company, employeeId, Category.TRAINING, current, corrected);
    }

    @Transactional
    public EmployeeComplianceRecord correctAso(UUID employeeId, UUID id, String expectedVersion,
            ExamType type, LocalDate examinedOn, LocalDate validUntil, String examName) {
        UUID company = requireAccess(employeeId, Category.ASO, true);
        var current = requireRecord(company, employeeId, Category.ASO, id, expectedVersion);
        var corrected = new EmployeeComplianceRecord(id, optionalText(examName), null, type, examinedOn,
                validUntil, current.inactiveAt(), null);
        return saveCorrection(company, employeeId, Category.ASO, current, corrected);
    }

    private EmployeeComplianceRecord requireRecord(UUID company, UUID employee, Category category, UUID id,
            String expectedVersion) {
        var current = records.lockRecord(company, employee, category, id)
                .orElseThrow(() -> new TenantResourceNotFoundException("Employee record"));
        if (!current.version().equals(expectedVersion)) {
            throw conflict("O cadastro do funcionário foi alterado por outra pessoa. Recarregue antes de salvar.");
        }
        return current;
    }

    private EmployeeComplianceRecord saveCorrection(UUID company, UUID employee, Category category,
            EmployeeComplianceRecord current, EmployeeComplianceRecord corrected) {
        validateValidity(corrected);
        if (!current.equals(corrected)) {
            records.correct(company, employee, category, corrected);
            audit.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.UPDATE,
                    "EmployeeComplianceRecord", corrected.id(), null, null, null);
        }
        return corrected;
    }

    @Transactional
    public void inactivate(UUID employeeId, Category category, UUID id) {
        UUID company = requireAccess(employeeId, category, true);
        if (records.inactivate(company, employeeId, category, id)) {
            audit.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.DEACTIVATE,
                    "EmployeeComplianceRecord", id, null, null, null);
        } else if (!records.exists(company, employeeId, category, id)) {
            throw new TenantResourceNotFoundException("Employee record");
        }
    }

    private EmployeeComplianceRecord create(UUID employeeId, Category category, EmployeeComplianceRecord record) {
        UUID company = requireAccess(employeeId, category, true);
        validateValidity(record);
        insert(company, employeeId, category, record);
        return record;
    }

    private void validateValidity(EmployeeComplianceRecord record) {
        if (record.validUntil() != null && record.validUntil().isBefore(record.recordedOn())) {
            throw new IllegalArgumentException("A validade não pode ser antes da data do registro.");
        }
    }

    private void insert(UUID company, UUID employeeId, Category category, EmployeeComplianceRecord record) {
        records.insert(company, employeeId, category, record);
        audit.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.CREATE,
                "EmployeeComplianceRecord", record.id(), null, null, null);
    }

    private UUID requireAccess(UUID employeeId, Category category, boolean write) {
        authorization.requirePermission(AccessModule.EMPLOYEES, category.read);
        if (write) {
            authorization.requirePermission(AccessModule.EMPLOYEES, category.manage);
        }
        UUID company = tenants.requireCurrentTenant().companyId();
        if (!employees.existsByIdAndCompanyId(employeeId, company)) {
            throw new TenantResourceNotFoundException("Employee");
        }
        return company;
    }

    private String optionalText(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private ApiException conflict(String detail) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, detail);
    }

    public record Renewal(EmployeeComplianceRecord record, boolean created) { }
}
