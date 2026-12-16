package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.employees.domain.Employee;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository.EmployeeIdentifiers;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.workforce.application.WorkforceAdministrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Importação de funcionários por planilha: a prévia confere tudo sem gravar; a confirmação recebe o mesmo arquivo
 * (pelo hash da prévia) e grava todas as linhas de uma vez, ou nenhuma. Duplicados só contam dentro da empresa.
 */
@Service
@RequiredArgsConstructor
public class EmployeeImportService {

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService authorization;
    private final EmployeeRepository employees;
    private final EmployeeManagementService management;
    private final WorkforceAdministrationService workforce;
    private final EmployeeImportSpreadsheet spreadsheet;

    public byte[] template() {
        authorization.requirePermission(AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        return spreadsheet.template();
    }

    @Transactional(readOnly = true)
    public Preview preview(byte[] content) {
        authorization.requirePermission(AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        return check(tenantContextHolder.requireCurrentTenant().companyId(), content);
    }

    @Transactional
    public Result confirm(byte[] content, String expectedHash) {
        authorization.requirePermission(AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        if (expectedHash == null || !expectedHash.equalsIgnoreCase(sha256(content))) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "A planilha mudou depois da conferência. Envie e confira o arquivo de novo.");
        }
        Preview preview = check(companyId, content);
        if (preview.invalidRows() > 0) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "A planilha tem linhas com erro. Corrija e confira de novo antes de importar.");
        }
        int employments = 0;
        try {
            for (CheckedRow row : preview.checked()) {
                Employee employee = management.createImported(companyId, row.command());
                employees.flush();
                if (preview.registersEmployment()) {
                    workforce.recordEmployment(employee.getId(), row.command().employmentStartDate(),
                            row.command().employmentEndDate());
                    employments++;
                }
            }
        } catch (DataIntegrityViolationException exception) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Outro cadastro usou um documento, PIS ou matrícula da planilha enquanto ela era importada. "
                            + "Confira de novo; nada foi gravado.");
        }
        return new Result(preview.checked().size(), employments);
    }

    private Preview check(UUID companyId, byte[] content) {
        List<EmployeeImportSpreadsheet.ParsedRow> parsed;
        try {
            parsed = spreadsheet.parse(content);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, exception.getMessage());
        }
        EmployeeIdentifiers existing = employees.findIdentifiers(companyId);
        Map<String, Integer> documents = new HashMap<>();
        Map<String, Integer> pisNumbers = new HashMap<>();
        Map<String, Integer> registrations = new HashMap<>();
        List<PreviewRow> rows = new ArrayList<>();
        List<CheckedRow> checked = new ArrayList<>();
        for (var row : parsed) {
            Map<String, String> errors = new LinkedHashMap<>(row.errors());
            Employee candidate = null;
            if (errors.isEmpty()) {
                try {
                    candidate = management.validateImportRow(companyId, row.command());
                } catch (IllegalArgumentException exception) {
                    errors.put("Linha", exception.getMessage());
                }
            }
            if (candidate != null) {
                duplicate(errors, EmployeeImportSpreadsheet.DOCUMENT_NUMBER, candidate.getDocumentNumber() == null ? null
                                : EmployeeIdentifiers.documentKey(candidate.getDocumentType(), candidate.getDocumentNumber()),
                        existing.documents(), documents, row.spreadsheetRow(), "documento");
                duplicate(errors, EmployeeImportSpreadsheet.PIS, candidate.getPis(), existing.pis(), pisNumbers,
                        row.spreadsheetRow(), "PIS");
                if (row.command().registrationNumber() != null && !row.command().registrationNumber().isBlank()) {
                    duplicate(errors, EmployeeImportSpreadsheet.REGISTRATION, candidate.getRegistrationNumber(),
                            existing.registrationNumbers(), registrations, row.spreadsheetRow(), "matrícula");
                }
            }
            List<PreviewError> rowErrors = errors.entrySet().stream()
                    .map(entry -> new PreviewError(entry.getKey(), entry.getValue())).toList();
            rows.add(new PreviewRow(row.spreadsheetRow(), row.command().fullName(), row.command().jobTitle(),
                    maskedDocument(row.command()), rowErrors));
            if (rowErrors.isEmpty()) checked.add(new CheckedRow(row.spreadsheetRow(), row.command()));
        }
        boolean registersEmployment = authorization.hasPermission(AccessModule.WORKFORCE, AccessAction.MANAGE_USERS);
        return new Preview(sha256(content), rows, checked, registersEmployment);
    }

    private static void duplicate(Map<String, String> errors, String column, String value, java.util.Set<String> existing,
                                  Map<String, Integer> seen, int spreadsheetRow, String name) {
        if (value == null) return;
        if (existing.contains(value)) {
            errors.putIfAbsent(column, "Já existe um funcionário com este " + name + " nesta empresa.");
        } else if (seen.containsKey(value)) {
            errors.putIfAbsent(column, "Este " + name + " se repete na linha " + seen.get(value) + " da planilha.");
        } else {
            seen.put(value, spreadsheetRow);
        }
    }

    /** Mostra só o tipo e o fim do documento: o suficiente para reconhecer a linha. */
    private static String maskedDocument(CreateEmployeeCommand command) {
        if (command.documentNumber() == null) return null;
        String compact = command.documentNumber().replaceAll("[\\s./-]", "");
        String end = compact.length() <= 4 ? compact : compact.substring(compact.length() - 4);
        String type = EmployeeImportSpreadsheet.documentLabel(command.documentType());
        return (type == null ? "Documento" : type) + " terminado em " + end;
    }

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 indisponível.", exception);
        }
    }

    public record PreviewError(String column, String message) { }
    public record PreviewRow(int spreadsheetRow, String fullName, String jobTitle, String document, List<PreviewError> errors) { }
    record CheckedRow(int spreadsheetRow, CreateEmployeeCommand command) { }

    public record Preview(String spreadsheetHash, List<PreviewRow> rows, List<CheckedRow> checked, boolean registersEmployment) {
        public int invalidRows() {
            return rows.size() - checked.size();
        }
    }

    public record Result(int created, int employmentsRegistered) { }
}
