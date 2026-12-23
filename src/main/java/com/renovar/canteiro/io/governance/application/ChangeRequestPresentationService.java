package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.contracts.domain.ContractRepository;
import com.renovar.canteiro.io.contracts.domain.ContractServiceRepository;
import com.renovar.canteiro.io.employees.domain.Employee;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.governance.application.comparison.ChangeRequestComparisonService;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.payables.domain.SupplierRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Builds the safe, human-readable view used by the company approval inbox. */
@Service
@RequiredArgsConstructor
public class ChangeRequestPresentationService {

    private static final String HISTORICAL = "Registro histórico indisponível";

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final ContractRepository contracts;
    private final ContractServiceRepository services;
    private final AccessAuthorizationService authorization;
    private final ReceivableRepository receivables;
    private final WorkRepository works;
    private final SupplierRepository suppliers;
    private final ObjectMapper mapper;
    private final ChangeRequestComparisonService comparison;

    public ChangeRequestListItem present(ChangeRequest request) {
        Map<String, Object> previous = safePayload(request, previousPayload(request));
        Map<String, Object> proposed = safePayload(request, request.getSnapshot().proposedData().values());
        Map<String, Object> proposedSummary = employeeSummary(request.getModule(), request.getSnapshot().proposedData().values());
        return new ChangeRequestListItem(
                request,
                requester(request),
                entity(request, proposedSummary),
                previous,
                proposed,
                proposedSummary,
                billingReview(request),
                settlementReview(request),
                payableReview(request),
                comparison.compare(request)
        );
    }

    private SettlementApprovalReview settlementReview(ChangeRequest request) {
        if (request.getModule() != AuditModule.RECEIVABLES
                || !authorization.hasPermission(AccessModule.RECEIVABLES, AccessAction.READ)
                || !authorization.hasPermission(AccessModule.RECEIVABLES, AccessAction.APPROVE)) {
            return null;
        }
        var proposal = request.getSnapshot().proposedData().values();
        UUID receivableId;
        try {
            if (proposal.get("receivableId") instanceof String id) {
                receivableId = UUID.fromString(id);
            } else if ("Receivable".equals(request.getEntityType()) && request.getEntityId() != null) {
                receivableId = request.getEntityId();
            } else {
                return null;
            }
        } catch (IllegalArgumentException invalidSnapshot) {
            return null;
        }
        UUID companyId = request.getCompanyId();
        var receivable = receivables.findByIdAndCompanyId(receivableId, companyId).orElse(null);
        if (receivable == null) return null;
        var contract = contracts.findByIdAndCompanyId(receivable.getContractId(), companyId).orElse(null);
        if (contract == null) return null;

        String amount = proposal.get("amount") instanceof String value && value.matches("-?[0-9]{1,17}\\.[0-9]{2}") ? value : null;
        LocalDate receivedOn = null;
        if (proposal.get("receivedOn") instanceof String date) {
            try {
                receivedOn = LocalDate.parse(date);
            } catch (DateTimeParseException invalidDate) {
                receivedOn = null;
            }
        }
        return new SettlementApprovalReview(receivable.getId(), safeText(receivable.getReference(), HISTORICAL),
                contract.getId(), safeText(contract.getName(), HISTORICAL), safeText(contract.getReference(), null),
                contract.getCurrency(), amount, receivedOn, enumValue(proposal.get("paymentMethod")));
    }

    private PayableApprovalReview payableReview(ChangeRequest request) {
        if (request.getModule() != AuditModule.PAYABLES || request.getOperation() != ChangeRequestOperation.CREATE
                || !"PayableCreation".equals(request.getEntityType())
                || !authorization.hasPermission(AccessModule.PAYABLES, AccessAction.READ)
                || !authorization.hasPermission(AccessModule.PAYABLES, AccessAction.APPROVE)) {
            return null;
        }
        var proposal = request.getSnapshot().proposedData().values();
        String scope = enumValue(proposal.get("financialScope"));
        if (scope == null || !(proposal.get("titles") instanceof List<?> lines) || lines.isEmpty()) return null;
        CurrencyCode currency;
        List<PayableApprovalReview.Title> titles = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        UUID companyId = request.getCompanyId();
        String workName = null;
        String contractName = null;
        String supplierName = null;
        try {
            // Same resolution the payable uses when it is created: the contract currency wins, otherwise the default.
            currency = CurrencyCode.defaultIfAbsent(proposal.get("currency") instanceof String code ? CurrencyCode.valueOf(code) : null);
            for (Object line : lines) {
                if (!(line instanceof Map<?, ?> title)
                        || !(title.get("originalAmount") instanceof String amount)
                        || !amount.matches("[0-9]{1,17}\\.[0-9]{2}")
                        || !(title.get("dueOn") instanceof String dueOn)) {
                    return null;
                }
                total = total.add(new BigDecimal(amount));
                titles.add(new PayableApprovalReview.Title(nullableText(title.get("reference")), LocalDate.parse(dueOn), amount));
            }
            if (proposal.get("workId") instanceof String workId) {
                workName = works.findByIdAndCompanyId(UUID.fromString(workId), companyId)
                        .map(work -> safeText(work.getName(), null)).orElse(null);
            }
            if (proposal.get("contractId") instanceof String contractId) {
                var contract = contracts.findByIdAndCompanyId(UUID.fromString(contractId), companyId).orElse(null);
                if (contract != null) {
                    contractName = safeText(contract.getName(), null);
                    currency = contract.getCurrency();
                }
            }
            if (proposal.get("supplierId") instanceof String supplierId) {
                supplierName = suppliers.find(companyId, UUID.fromString(supplierId))
                        .map(supplier -> safeText(supplier.name(), null)).orElse(null);
            }
        } catch (IllegalArgumentException | DateTimeParseException invalidSnapshot) {
            return null;
        }
        return new PayableApprovalReview(scope, workName, contractName, supplierName, currency,
                total.setScale(2).toPlainString(), List.copyOf(titles));
    }

    private BillingApprovalReview billingReview(ChangeRequest request) {
        if (request.getModule() != AuditModule.BILLING || request.getOperation() != ChangeRequestOperation.CREATE
                || !"NetBillingInstallment".equals(request.getEntityType())
                || !authorization.hasPermission(AccessModule.BILLING, AccessAction.READ)
                || !authorization.hasPermission(AccessModule.BILLING, AccessAction.APPROVE)) {
            return null;
        }

        var snapshot = request.getSnapshot().proposedData().values();
        if (!(snapshot.get("contractId") instanceof String contractId)
                || !(snapshot.get("dueOn") instanceof String dueOn)
                || !(snapshot.get("allocations") instanceof List<?> allocations) || allocations.isEmpty()) {
            return null;
        }
        UUID contractKey;
        LocalDate dueDate;
        Map<UUID, BigDecimal> amounts = new LinkedHashMap<>();
        try {
            contractKey = UUID.fromString(contractId);
            dueDate = LocalDate.parse(dueOn);
            for (Object allocation : allocations) {
                if (!(allocation instanceof Map<?, ?> line)
                        || !(line.get("contractServiceId") instanceof String serviceId)
                        || !(line.get("netAmount") instanceof String amount)
                        || !amount.matches("[0-9]{1,17}\\.[0-9]{2}")) {
                    return null;
                }
                BigDecimal value = new BigDecimal(amount);
                if (value.signum() <= 0) return null;
                amounts.merge(UUID.fromString(serviceId), value, BigDecimal::add);
            }
        } catch (IllegalArgumentException | DateTimeParseException invalidSnapshot) {
            return null;
        }

        UUID companyId = request.getCompanyId();
        var contract = contracts.findByIdAndCompanyId(contractKey, companyId).orElse(null);
        if (contract == null) return null;

        List<BillingApprovalReview.Service> destinations = new ArrayList<>();
        for (var entry : amounts.entrySet()) {
            var service = services.findByIdAndCompanyId(entry.getKey(), companyId)
                    .filter(candidate -> contractKey.equals(candidate.getContractId())).orElse(null);
            if (service == null) return null;
            destinations.add(new BillingApprovalReview.Service(service.getId(), safeText(service.getName(), HISTORICAL),
                    entry.getValue().toPlainString()));
        }
        String reference = safeText(contract.getReference(), null);
        BigDecimal total = amounts.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return new BillingApprovalReview(contractKey, safeText(contract.getName(), HISTORICAL), reference,
                contract.getCurrency(), dueDate, total.toPlainString(), List.copyOf(destinations));
    }

    public boolean matchesSearch(ChangeRequestListItem item, String search) {
        if (search == null) {
            return true;
        }
        String normalizedSearch = search.toLowerCase(Locale.ROOT);
        return contains(item.requester().displayName(), normalizedSearch)
                || contains(item.entity().displayName(), normalizedSearch);
    }

    private ChangeRequestRequesterProjection requester(ChangeRequest request) {
        return employeeRepository.findByUserIdAndCompanyId(request.getRequesterUserId(), request.getCompanyId())
                .map(employee -> new ChangeRequestRequesterProjection(
                        request.getRequesterUserId(),
                        safeText(employee.getFullName(), HISTORICAL),
                        employee.getId(),
                        employee.getPhotoStorageKey() == null ? null
                                : "/api/v1/company/employees/" + employee.getId() + "/photo"
                ))
                .orElseGet(() -> new ChangeRequestRequesterProjection(
                        request.getRequesterUserId(),
                        userRepository.findById(request.getRequesterUserId())
                                .map(user -> safeText(user.getDisplayName(), safeText(user.getEmail(), "Usuário da empresa")))
                                .orElse(HISTORICAL),
                        null,
                        null
                ));
    }

    private ChangeRequestEntityProjection entity(ChangeRequest request, Map<String, Object> proposedSummary) {
        String displayName = switch (request.getModule()) {
            case EMPLOYEES -> employeeDisplayName(request, proposedSummary);
            case VACATIONS, NOTICE_PERIODS -> employeeRepository.findByIdAndCompanyId(
                            UUID.fromString((String) request.getSnapshot().proposedData().values().get("employeeId")),
                            request.getCompanyId())
                    .map(Employee::getFullName).map(value -> safeText(value, HISTORICAL)).orElse(HISTORICAL);
            case PAYABLES -> "PayableCreation".equals(request.getEntityType())
                    ? payableCreationTitle(request.getSnapshot().proposedData().values())
                    : entityTitle(request.getSnapshot().proposedData().values(), previousPayload(request));
            case WORK_DIARY -> diaryTitle(request);
            case CUSTOMERS -> safeText(comparison.displayName(request),
                    entityTitle(request.getSnapshot().proposedData().values(), previousPayload(request)));
            default -> entityTitle(request.getSnapshot().proposedData().values(), previousPayload(request));
        };
        return new ChangeRequestEntityProjection(request.getEntityType(), request.getEntityId(), displayName);
    }

    /** O aprovador precisa saber de qual dia e obra é o diário, inclusive quando ele ainda não existe. */
    private String diaryTitle(ChangeRequest request) {
        if (!(request.getSnapshot().proposedData().values().get("command") instanceof String command)) {
            return HISTORICAL;
        }
        try {
            JsonNode node = mapper.readTree(command);
            LocalDate date = LocalDate.parse(node.path("date").asString());
            String work = works.findByIdAndCompanyId(UUID.fromString(node.path("workId").asString()), request.getCompanyId())
                    .map(found -> safeText(found.getName(), null)).orElse(null);
            String day = "Diário de " + date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
            return work == null ? day : day + " · " + work;
        } catch (JacksonException | DateTimeParseException | IllegalArgumentException exception) {
            return HISTORICAL;
        }
    }

    private String employeeDisplayName(ChangeRequest request, Map<String, Object> proposedSummary) {
        if (request.getEntityId() != null) {
            return employeeRepository.findByIdAndCompanyId(request.getEntityId(), request.getCompanyId())
                    .map(Employee::getFullName)
                    .map(value -> safeText(value, HISTORICAL))
                    .orElseGet(() -> stringValue(proposedSummary.get("fullName"), HISTORICAL));
        }
        return stringValue(proposedSummary.get("fullName"), HISTORICAL);
    }

    private Map<String, Object> employeeSummary(AuditModule module, Map<String, Object> payload) {
        if (module != AuditModule.EMPLOYEES) {
            return Map.of();
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("fullName", nullableText(payload.get("fullName")));
        summary.put("jobTitle", nullableText(payload.get("jobTitle")));
        summary.put("department", nullableText(payload.get("department")));
        summary.put("employmentType", enumValue(payload.get("employmentType")));
        summary.put("currentlyEmployed", booleanValue(payload.get("currentlyEmployed")));
        summary.put("hasDocument", hasValue(payload.get("documentNumber")) || Boolean.TRUE.equals(payload.get("hasDocument")));
        summary.put("hasCompensationAmount", hasValue(payload.get("compensationAmount"))
                || Boolean.TRUE.equals(payload.get("hasCompensationAmount")));
        return Collections.unmodifiableMap(summary);
    }

    private Map<String, Object> safePayload(ChangeRequest request, Map<String, Object> payload) {
        if (request.getModule() == AuditModule.EMPLOYEES) {
            return employeeSummary(request.getModule(), payload);
        }
        Map<String, Object> safePayload = new LinkedHashMap<>();
        if (request.getModule() == AuditModule.VACATIONS || request.getModule() == AuditModule.NOTICE_PERIODS) {
            copySafeText(payload, safePayload, "employeeId");
            copySafeText(payload, safePayload, "employmentId");
            copySafeText(payload, safePayload, "startedOn");
            copySafeText(payload, safePayload, "plannedEndOn");
            copySafeText(payload, safePayload, "reason");
            return Collections.unmodifiableMap(safePayload);
        }
        copySafeText(payload, safePayload, "name");
        copySafeText(payload, safePayload, "title");
        copySafeText(payload, safePayload, "code");
        copySafeText(payload, safePayload, "reference");
        copySafeText(payload, safePayload, "status");
        copySafeBoolean(payload, safePayload, "active");
        return Collections.unmodifiableMap(safePayload);
    }

    private String payableCreationTitle(Map<String, Object> proposal) {
        if (!(proposal.get("titles") instanceof List<?> lines) || lines.isEmpty()) return HISTORICAL;
        String first = lines.getFirst() instanceof Map<?, ?> title ? nullableText(title.get("reference")) : null;
        if (first == null) return lines.size() == 1 ? "1 título" : lines.size() + " títulos";
        return lines.size() == 1 ? first : first + " e mais " + (lines.size() - 1);
    }

    private String entityTitle(Map<String, Object> proposed, Map<String, Object> previous) {
        for (String key : new String[]{"name", "title", "reference", "code"}) {
            String value = nullableText(proposed.get(key));
            if (value != null) {
                return value;
            }
            value = nullableText(previous.get(key));
            if (value != null) {
                return value;
            }
        }
        return HISTORICAL;
    }

    private Map<String, Object> previousPayload(ChangeRequest request) {
        return request.getSnapshot().beforeData() == null ? Map.of() : request.getSnapshot().beforeData().values();
    }

    private void copySafeText(Map<String, Object> source, Map<String, Object> target, String key) {
        String value = nullableText(source.get(key));
        if (value != null) {
            target.put(key, value);
        }
    }

    private void copySafeBoolean(Map<String, Object> source, Map<String, Object> target, String key) {
        Boolean value = booleanValue(source.get(key));
        if (value != null) {
            target.put(key, value);
        }
    }

    private boolean contains(String value, String normalizedSearch) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(normalizedSearch);
    }

    private String enumValue(Object value) {
        return value instanceof String text && text.matches("[A-Z_]{1,64}") ? text : null;
    }

    private Boolean booleanValue(Object value) {
        return value instanceof Boolean bool ? bool : null;
    }

    private boolean hasValue(Object value) {
        return value instanceof String text && !text.isBlank();
    }

    private String stringValue(Object value, String fallback) {
        String text = nullableText(value);
        return text == null ? fallback : text;
    }

    private String nullableText(Object value) {
        return value instanceof String text && !text.isBlank() ? safeText(text, null) : null;
    }

    private String safeText(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String cleaned = value.replaceAll("[\\p{Cntrl}]", " ").trim();
        if (cleaned.isEmpty()) {
            return fallback;
        }
        return cleaned.length() > 160 ? cleaned.substring(0, 160) : cleaned;
    }
}
