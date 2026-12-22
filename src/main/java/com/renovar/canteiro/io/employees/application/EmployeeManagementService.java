package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.employees.domain.Employee;
import com.renovar.canteiro.io.employees.domain.EmployeeDocumentType;
import com.renovar.canteiro.io.employees.domain.EmployeeMinimumAge;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.employees.domain.EmployeeRegistrationNumberGenerator;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.application.ChangeRequestService;
import com.renovar.canteiro.io.governance.application.CreateChangeRequestCommand;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.AuditPayload;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.governance.domain.ChangeRequestSnapshot;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import com.renovar.canteiro.io.workforce.application.WorkforceAdministrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EmployeeManagementService {
    private static final String IMPORT_PREVIEW_REGISTRATION = "IMPORTACAO";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Sao_Paulo");

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService authorizationService;
    private final EmployeeRepository employeeRepository;
    private final EmployeeRegistrationNumberGenerator employeeRegistrationNumberGenerator;
    private final CompanyRepository companyRepository;
    private final ChangeRequestService changeRequestService;
    private final AuditEventRecorder auditEventRecorder;
    private final WorkforceAdministrationService workforce;
    private final Clock clock;

    @Transactional
    public EmployeeChangeResult create(CreateEmployeeCommand command) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        ChangeAuthorizationMode mode = authorizationService.requireChangeAuthorization(
                AccessModule.EMPLOYEES, ChangeOperation.CREATE
        );
        Employee candidate = newEmployee(companyId, command);
        requireUniqueIdentifiers(companyId, candidate, null);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            ChangeRequest request = changeRequestService.create(new CreateChangeRequestCommand(
                    AuditModule.EMPLOYEES, ChangeRequestOperation.CREATE, "Employee", null, 0,
                    new ChangeRequestSnapshot(null, new AuditPayload(proposal(command))), command.justification()
            ));
            return new EmployeeChangeResult(null, request, mode);
        }
        Employee employee = saveUnique(candidate);
        recordAdmission(employee);
        auditEventRecorder.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.CREATE, "Employee", employee.getId(),
                null, auditData(employee), Map.of("origin", "direct"));
        return new EmployeeChangeResult(employee, null, mode);
    }

    @Transactional(readOnly = true)
    public Employee find(UUID employeeId) {
        authorizationService.requirePermission(AccessModule.EMPLOYEES, AccessAction.READ);
        return findInCurrentCompany(employeeId);
    }

    @Transactional(readOnly = true)
    public Page<Employee> findAll(EmployeeFilter filter, Pageable pageable) {
        authorizationService.requirePermission(AccessModule.EMPLOYEES, AccessAction.READ);
        return employeeRepository.findByCompanyId(tenantContextHolder.requireCurrentTenant().companyId(), filter, pageable);
    }

    @Transactional(readOnly = true)
    public Employee findInCurrentCompany(UUID employeeId) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        return employeeRepository.findByIdAndCompanyId(employeeId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Employee"));
    }

    @Transactional
    public Employee applyApprovedCreation(ChangeRequest request) {
        Employee candidate = newEmployee(request.getCompanyId(), fromProposal(request.getSnapshot().proposedData().values()));
        requireUniqueIdentifiers(request.getCompanyId(), candidate, null);
        Employee employee = saveUnique(candidate);
        recordAdmission(employee);
        auditEventRecorder.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.CREATE, "Employee", employee.getId(),
                null, auditData(employee), Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString()));
        return employee;
    }

    /** Monta o funcionário só para validar uma linha de importação: não grava nem consome número de matrícula. */
    public Employee validateImportRow(UUID companyId, CreateEmployeeCommand command) {
        String registration = command.registrationNumber() == null || command.registrationNumber().isBlank()
                ? IMPORT_PREVIEW_REGISTRATION : command.registrationNumber();
        checkMinimumAge(command);
        return Employee.create(companyId, command.fullName(), command.preferredName(), command.jobTitle(),
                command.department(), command.phone(), registration, command.documentType(),
                command.documentNumber(), command.pis(), command.birthDate(), command.employmentType(), command.employmentStartDate(),
                command.employmentEndDate(), command.currentlyEmployed(), command.gender(), command.ethnicity(),
                command.compensationFrequency(), decimal(command.compensationAmount()));
    }

    /** Grava uma linha já conferida da importação; a permissão de cadastro direto é exigida por quem chama. */
    @Transactional
    public Employee createImported(UUID companyId, CreateEmployeeCommand command) {
        Employee employee = employeeRepository.save(newEmployee(companyId, command));
        auditEventRecorder.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.CREATE, "Employee", employee.getId(),
                null, auditData(employee), Map.of("origin", "spreadsheet-import"));
        return employee;
    }

    /** Quem pode registrar vínculos não informa a mesma admissão duas vezes; os outros a têm registrada na lotação. */
    private void recordAdmission(Employee employee) {
        if (authorizationService.hasPermission(AccessModule.WORKFORCE, AccessAction.MANAGE_USERS)) {
            workforce.recordEmployment(employee.getId(), employee.getEmploymentStartDate(), employee.getEmploymentEndDate());
        }
    }

    private Employee saveUnique(Employee employee) {
        try {
            Employee saved = employeeRepository.save(employee);
            employeeRepository.flush();
            return saved;
        } catch (DataIntegrityViolationException exception) {
            // Dois cadastros ao mesmo tempo: o índice do banco decide.
            throw duplicate("documentNumber", "Outro cadastro acabou de usar este documento ou matrícula nesta empresa.");
        }
    }

    private void requireUniqueIdentifiers(UUID companyId, Employee candidate, Employee current) {
        EmployeeRepository.EmployeeIdentifiers existing = employeeRepository.findIdentifiers(companyId);
        String document = documentKey(candidate);
        if (document != null && !document.equals(documentKey(current)) && existing.documents().contains(document)) {
            throw duplicate("documentNumber", candidate.getDocumentType() == EmployeeDocumentType.CPF
                    ? "Já existe um funcionário com este CPF nesta empresa."
                    : "Já existe um funcionário com este documento nesta empresa.");
        }
        if (candidate.getPis() != null && (current == null || !candidate.getPis().equals(current.getPis()))
                && existing.pis().contains(candidate.getPis())) {
            throw duplicate("pis", "Já existe um funcionário com este PIS nesta empresa.");
        }
        if (current == null && existing.registrationNumbers().contains(candidate.getRegistrationNumber())) {
            throw duplicate("registrationNumber", "Já existe um funcionário com esta matrícula nesta empresa.");
        }
    }

    private static String documentKey(Employee employee) {
        return employee == null || employee.getDocumentNumber() == null ? null
                : EmployeeRepository.EmployeeIdentifiers.documentKey(employee.getDocumentType(), employee.getDocumentNumber());
    }

    private static ApiException duplicate(String field, String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message,
                List.of(new FieldViolation(field, message)), "EMPLOYEE_ALREADY_EXISTS");
    }

    private void requireMinimumAge(CreateEmployeeCommand command) {
        try {
            checkMinimumAge(command);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, exception.getMessage(),
                    List.of(new FieldViolation("birthDate", exception.getMessage())), "EMPLOYEE_MINIMUM_AGE");
        }
    }

    private void checkMinimumAge(CreateEmployeeCommand command) {
        EmployeeMinimumAge.require(command.birthDate(), command.employmentType(), command.employmentStartDate(),
                LocalDate.now(clock.withZone(BUSINESS_ZONE)));
    }

    @Transactional
    public Employee update(UUID employeeId, CreateEmployeeCommand command) {
        authorizationService.requirePermission(AccessModule.EMPLOYEES, AccessAction.UPDATE_DIRECT);
        Employee current = findInCurrentCompany(employeeId);
        Employee updated = current.updateProfile(command.fullName(), command.preferredName(), command.jobTitle(), command.department(),
                command.phone(), command.documentType(), command.documentNumber(), command.pis(), command.birthDate(),
                command.employmentType(), command.employmentStartDate(), command.employmentEndDate(), command.currentlyEmployed(),
                command.gender(), command.ethnicity(), command.compensationFrequency(), decimal(command.compensationAmount()));
        // Cadastro antigo fora da regra continua editável nos outros campos; a idade só é conferida quando ela muda.
        if (!Objects.equals(current.getBirthDate(), updated.getBirthDate())
                || current.getEmploymentType() != updated.getEmploymentType()
                || !Objects.equals(current.getEmploymentStartDate(), updated.getEmploymentStartDate())) {
            requireMinimumAge(command);
        }
        requireUniqueIdentifiers(current.getCompanyId(), updated, current);
        Employee saved = saveUnique(updated);
        auditEventRecorder.recordUndoableAction(AuditModule.EMPLOYEES, AuditAction.UPDATE, "Employee", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "direct"),
                EmployeeUndoHandler.state(current), EmployeeUndoHandler.state(saved));
        return saved;
    }

    private Employee newEmployee(UUID companyId, CreateEmployeeCommand command) {
        requireMinimumAge(command);
        String registrationNumber = command.registrationNumber() == null || command.registrationNumber().isBlank()
                ? employeeRegistrationNumberGenerator.nextRegistrationNumber(companyId,
                companyRepository.findById(companyId).orElseThrow().getCorporateName())
                : command.registrationNumber();
        return Employee.create(companyId, command.fullName(), command.preferredName(), command.jobTitle(),
                command.department(), command.phone(), registrationNumber, command.documentType(),
                command.documentNumber(), command.pis(), command.birthDate(), command.employmentType(), command.employmentStartDate(),
                command.employmentEndDate(), command.currentlyEmployed(), command.gender(), command.ethnicity(),
                command.compensationFrequency(), decimal(command.compensationAmount()));
    }

    private Map<String, Object> proposal(CreateEmployeeCommand command) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("fullName", command.fullName());
        values.put("preferredName", command.preferredName());
        values.put("jobTitle", command.jobTitle());
        values.put("department", command.department());
        values.put("phone", command.phone());
        values.put("registrationNumber", command.registrationNumber());
        values.put("documentType", command.documentType() == null ? null : command.documentType().name());
        values.put("documentNumber", command.documentNumber());
        values.put("pis", command.pis());
        values.put("birthDate", command.birthDate() == null ? null : command.birthDate().toString());
        values.put("employmentType", command.employmentType() == null ? null : command.employmentType().name());
        values.put("employmentStartDate", command.employmentStartDate() == null ? null : command.employmentStartDate().toString());
        values.put("employmentEndDate", command.employmentEndDate() == null ? null : command.employmentEndDate().toString());
        values.put("currentlyEmployed", command.currentlyEmployed());
        values.put("gender", command.gender() == null ? null : command.gender().name());
        values.put("ethnicity", command.ethnicity() == null ? null : command.ethnicity().name());
        values.put("compensationAmount", command.compensationAmount());
        values.put("compensationFrequency", command.compensationFrequency() == null ? null : command.compensationFrequency().name());
        return values;
    }

    private CreateEmployeeCommand fromProposal(Map<String, Object> values) {
        return new CreateEmployeeCommand(
                (String) values.get("fullName"),
                (String) values.get("preferredName"),
                (String) values.get("jobTitle"),
                (String) values.get("department"),
                (String) values.get("phone"),
                (String) values.get("registrationNumber"),
                enumValue(com.renovar.canteiro.io.employees.domain.EmployeeDocumentType.class, values.get("documentType")),
                (String) values.get("documentNumber"),
                (String) values.get("pis"),
                localDate(values.get("birthDate")),
                enumValue(com.renovar.canteiro.io.employees.domain.EmployeeEmploymentType.class, values.get("employmentType")),
                localDate(values.get("employmentStartDate")),
                localDate(values.get("employmentEndDate")),
                (Boolean) values.get("currentlyEmployed"),
                enumValue(com.renovar.canteiro.io.employees.domain.EmployeeGender.class, values.get("gender")),
                enumValue(com.renovar.canteiro.io.employees.domain.EmployeeEthnicity.class, values.get("ethnicity")),
                (String) values.get("compensationAmount"),
                enumValue(com.renovar.canteiro.io.employees.domain.EmployeeCompensationFrequency.class, values.get("compensationFrequency")),
                null
        );
    }

    private Map<String, Object> auditData(Employee employee) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("fullName", employee.getFullName());
        values.put("jobTitle", employee.getJobTitle());
        values.put("department", employee.getDepartment());
        values.put("employmentType", employee.getEmploymentType() == null ? null : employee.getEmploymentType().name());
        values.put("documentType", employee.getDocumentType() == null ? null : employee.getDocumentType().name());
        values.put("hasDocument", employee.getDocumentNumber() != null);
        values.put("hasPis", employee.getPis() != null);
        values.put("currentlyEmployed", employee.isCurrentlyEmployed());
        values.put("hasCompensationAmount", employee.getCompensationAmount() != null);
        values.put("active", employee.isActive());
        values.put("hasSystemAccess", employee.getUserId() != null);
        return values;
    }

    private BigDecimal decimal(String value) {
        return value == null || value.isBlank() ? null : new BigDecimal(value);
    }

    private java.time.LocalDate localDate(Object value) {
        return value == null ? null : java.time.LocalDate.parse((String) value);
    }

    private <T extends Enum<T>> T enumValue(Class<T> type, Object value) {
        return value == null ? null : Enum.valueOf(type, (String) value);
    }
}
