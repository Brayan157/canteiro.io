package com.renovar.canteiro.io.workforce.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import com.renovar.canteiro.io.workforce.domain.EmployeeEmployment;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm.ContractType;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm.Operation;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTermRepository;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class EmploymentContractTermService {
    private final WorkforceRepository workforce;
    private final EmploymentContractTermRepository terms;
    private final AccessAuthorizationService authorization;
    private final TenantContextHolder tenants;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public History history(UUID employmentId, int offset, int limit) {
        authorization.requirePermission(AccessModule.EMPLOYEES, AccessAction.VIEW_EMPLOYMENT_TERMS);
        UUID companyId = tenants.requireCurrentTenant().companyId();
        var employment = employment(companyId, employmentId);
        var revisions = terms.history(companyId, employmentId, offset, limit);
        var current = offset == 0 ? revisions.stream().findFirst()
                : terms.history(companyId, employmentId, 0, 1).stream().findFirst();
        LocalDate asOf = LocalDate.now(clock.withZone(EmploymentDates.ZONE));
        return new History(employment.id(), employment.version(), employment.startedOn(), employment.endedOn(),
                asOf, EmploymentDates.contractStatus(employment, current.orElse(null), asOf),
                current.orElse(null), revisions);
    }

    @Transactional
    public EmploymentContractTerm record(UUID employmentId, long expectedVersion, Operation operation,
                                         ContractType contractType, LocalDate plannedEndOn) {
        return record(employmentId, expectedVersion, operation, contractType, plannedEndOn, null);
    }

    void requireWritePermission() {
        authorization.requirePermission(AccessModule.EMPLOYEES, AccessAction.VIEW_EMPLOYMENT_TERMS);
        authorization.requirePermission(AccessModule.EMPLOYEES, AccessAction.MANAGE_EMPLOYMENT_TERMS);
    }

    boolean matchesInitial(TenantContext tenant, UUID employmentId, ContractType type, LocalDate plannedEndOn) {
        return terms.findVersion(tenant.companyId(), employmentId, 1)
                .filter(term -> matches(term, tenant, Operation.RECORD, type, plannedEndOn)).isPresent();
    }

    @Transactional
    public EmploymentContractTerm record(UUID employmentId, long expectedVersion, Operation operation,
                                         ContractType contractType, LocalDate plannedEndOn, UUID operationId) {
        requireWritePermission();
        var tenant = tenants.requireCurrentTenant();
        UUID companyId = tenant.companyId();
        var employment = employment(companyId, employmentId);
        workforce.lockEmployee(companyId, employment.employeeId());
        employment = employment(companyId, employmentId);
        if (operationId != null) {
            var replay = terms.findOperation(companyId, employmentId, operationId);
            if (replay.isPresent()) {
                var term = replay.get();
                if (term.employmentVersion() - 1 == expectedVersion
                        && matches(term, tenant, operation, contractType, plannedEndOn)) {
                    return term;
                }
                throw conflict("Esta operação de vínculo já foi enviada.");
            }
        }
        if (employment.version() != expectedVersion) {
            throw conflict("O vínculo foi alterado por outra pessoa. Recarregue a página.");
        }
        var previous = terms.history(companyId, employmentId, 0, 1).stream().findFirst();
        if (plannedEndOn != null && plannedEndOn.isBefore(employment.startedOn())
                || contractType == ContractType.PROBATION && plannedEndOn == null
                || contractType == ContractType.INDEFINITE && plannedEndOn != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    "O fim previsto não combina com o tipo de contrato ou com o início do vínculo.");
        }
        validateCommonTermDuration(employment.startedOn(), plannedEndOn, contractType);
        boolean valid = switch (operation) {
            case RECORD -> previous.isEmpty();
            case EXTEND -> employment.endedOn() == null && previous.filter(term ->
                    term.operation() == Operation.RECORD && term.contractType() == contractType
                            && term.plannedEndOn() != null && plannedEndOn != null
                            && plannedEndOn.isAfter(term.plannedEndOn())).isPresent();
            case MAKE_INDEFINITE -> employment.endedOn() == null && contractType == ContractType.INDEFINITE
                    && previous.filter(term -> term.contractType() != ContractType.INDEFINITE).isPresent();
        };
        if (!valid) {
            throw conflict("A operação não combina com o tipo de vínculo registrado.");
        }
        if (!terms.advanceVersion(companyId, employmentId, expectedVersion)) {
            throw conflict("O vínculo foi alterado por outra pessoa. Recarregue a página.");
        }
        var revision = new EmploymentContractTerm(expectedVersion + 1, operation, contractType, plannedEndOn,
                tenant.userId(), clock.instant());
        terms.append(companyId, employment, revision, operationId);
        audit.recordDirectAction(AuditModule.EMPLOYEES, AuditAction.UPDATE, "EmployeeEmployment", employmentId,
                null, Map.of("version", revision.employmentVersion()), null);
        return revision;
    }

    private boolean matches(EmploymentContractTerm term, TenantContext tenant, Operation operation,
                            ContractType type, LocalDate plannedEndOn) {
        return term.operation() == operation && term.contractType() == type
                && Objects.equals(term.plannedEndOn(), plannedEndOn) && term.recordedByUserId().equals(tenant.userId());
    }

    private void validateCommonTermDuration(LocalDate startedOn, LocalDate plannedEndOn, ContractType type) {
        if (plannedEndOn == null) {
            return;
        }
        LocalDate maximumEnd = type == ContractType.PROBATION ? startedOn.plusDays(89)
                : startedOn.plusYears(2).minusDays(1);
        if (plannedEndOn.isAfter(maximumEnd)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    "O fim previsto passa do prazo máximo desse tipo de contrato.");
        }
    }

    private EmployeeEmployment employment(UUID companyId, UUID employmentId) {
        return workforce.findEmployment(companyId, employmentId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Employment"));
    }

    private ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }

    public record History(UUID employmentId, long version, LocalDate startedOn, LocalDate endedOn, LocalDate asOf,
                          EmploymentDates.Status status, EmploymentContractTerm current,
                          List<EmploymentContractTerm> revisions) { }
}
