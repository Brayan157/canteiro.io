package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.employees.domain.Employee;
import com.renovar.canteiro.io.employees.domain.EmployeeCompensationFrequency;
import com.renovar.canteiro.io.employees.domain.EmployeeDocumentType;
import com.renovar.canteiro.io.employees.domain.EmployeeEmploymentType;
import com.renovar.canteiro.io.employees.domain.EmployeeEthnicity;
import com.renovar.canteiro.io.employees.domain.EmployeeGender;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Editar funcionário só existe com alçada direta, então desfazer também. */
@Component
@RequiredArgsConstructor
class EmployeeUndoHandler implements UndoHandler {
    private final AccessAuthorizationService authorization;
    private final EmployeeRepository employees;
    private final EmployeeManagementService service;

    static Map<String, Object> state(Employee employee) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("fullName", employee.getFullName());
        state.put("preferredName", employee.getPreferredName());
        state.put("jobTitle", employee.getJobTitle());
        state.put("department", employee.getDepartment());
        state.put("phone", employee.getPhone());
        state.put("documentType", text(employee.getDocumentType()));
        state.put("documentNumber", employee.getDocumentNumber());
        state.put("pis", employee.getPis());
        state.put("birthDate", text(employee.getBirthDate()));
        state.put("employmentType", text(employee.getEmploymentType()));
        state.put("employmentStartDate", text(employee.getEmploymentStartDate()));
        state.put("employmentEndDate", text(employee.getEmploymentEndDate()));
        state.put("currentlyEmployed", employee.isCurrentlyEmployed());
        state.put("gender", text(employee.getGender()));
        state.put("ethnicity", text(employee.getEthnicity()));
        state.put("compensationAmount", employee.getCompensationAmount() == null ? null : employee.getCompensationAmount().stripTrailingZeros().toPlainString());
        state.put("compensationFrequency", text(employee.getCompensationFrequency()));
        return state;
    }

    @Override
    public String entityType() {
        return "Employee";
    }

    @Override
    public boolean permitted() {
        return authorization.hasPermission(AccessModule.EMPLOYEES, AccessAction.READ)
                && authorization.hasPermission(AccessModule.EMPLOYEES, AccessAction.UPDATE_DIRECT);
    }

    @Override
    public Optional<ChangeAuthorizationMode> authority(Map<String, Object> current, Map<String, Object> target) {
        return permitted() ? Optional.of(ChangeAuthorizationMode.DIRECT) : Optional.empty();
    }

    @Override
    public Map<String, Object> currentState(UUID companyId, UUID entityId) {
        return employees.findByIdAndCompanyId(entityId, companyId).map(EmployeeUndoHandler::state)
                .orElseThrow(() -> new TenantResourceNotFoundException("Employee"));
    }

    @Override
    public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
        return new UndoFields(current, target)
                .text("fullName", "Nome completo")
                .text("preferredName", "Nome social")
                .text("jobTitle", "Cargo")
                .text("department", "Setor")
                .text("phone", "Telefone")
                .text("documentType", "Tipo de documento", value -> EmployeeImportSpreadsheet.DOCUMENT_LABELS.get(EmployeeDocumentType.valueOf(value)))
                .text("documentNumber", "Documento")
                .text("pis", "PIS", EmployeeUndoHandler::maskedPis)
                .date("birthDate", "Nascimento")
                .text("employmentType", "Vínculo", value -> EmployeeImportSpreadsheet.EMPLOYMENT_LABELS.get(EmployeeEmploymentType.valueOf(value)))
                .date("employmentStartDate", "Admissão")
                .date("employmentEndDate", "Desligamento")
                .choice("currentlyEmployed", "Trabalha na empresa", Map.of("true", "Sim", "false", "Não"))
                .text("gender", "Gênero", value -> EmployeeImportSpreadsheet.GENDER_LABELS.get(EmployeeGender.valueOf(value)))
                .text("ethnicity", "Cor ou raça", value -> EmployeeImportSpreadsheet.ETHNICITY_LABELS.get(EmployeeEthnicity.valueOf(value)))
                .text("compensationAmount", "Remuneração", EmployeeUndoHandler::money)
                .text("compensationFrequency", "Frequência da remuneração", value -> EmployeeImportSpreadsheet.FREQUENCY_LABELS.get(EmployeeCompensationFrequency.valueOf(value)))
                .list();
    }

    @Override
    public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
        service.update(entityId, new CreateEmployeeCommand(
                (String) target.get("fullName"), (String) target.get("preferredName"), (String) target.get("jobTitle"),
                (String) target.get("department"), (String) target.get("phone"), null,
                choice(EmployeeDocumentType.class, target.get("documentType")), (String) target.get("documentNumber"), (String) target.get("pis"),
                date(target.get("birthDate")), choice(EmployeeEmploymentType.class, target.get("employmentType")), date(target.get("employmentStartDate")),
                date(target.get("employmentEndDate")), Boolean.TRUE.equals(target.get("currentlyEmployed")), choice(EmployeeGender.class, target.get("gender")),
                choice(EmployeeEthnicity.class, target.get("ethnicity")), (String) target.get("compensationAmount"), choice(EmployeeCompensationFrequency.class, target.get("compensationFrequency")), reason));
        return null;
    }

    /** O mesmo recorte que a tela do funcionário mostra. */
    private static String maskedPis(String pis) {
        return "***.*****." + pis.substring(8, 10) + "-" + pis.substring(10);
    }

    private static String money(String amount) {
        return NumberFormat.getCurrencyInstance(Locale.of("pt", "BR")).format(new BigDecimal(amount));
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static LocalDate date(Object value) {
        return value == null ? null : LocalDate.parse((String) value);
    }

    private static <T extends Enum<T>> T choice(Class<T> type, Object value) {
        return value == null ? null : Enum.valueOf(type, (String) value);
    }
}
