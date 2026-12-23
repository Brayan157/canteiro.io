package com.renovar.canteiro.io.workforce.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.application.ChangeRequestApprovalHandler;
import com.renovar.canteiro.io.governance.application.ChangeRequestService;
import com.renovar.canteiro.io.governance.application.CreateChangeRequestCommand;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.AuditPayload;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.governance.domain.ChangeRequestSnapshot;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.workforce.domain.EmployeeEmployment;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Status;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriod;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriodRepository;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriodRepository.Deadline;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class EmploymentPeriodService implements ChangeRequestApprovalHandler {
    private static final String ENTITY = "EmploymentPeriod";
    private final WorkforceRepository workforce;
    private final EmploymentPeriodRepository periods;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final ChangeRequestService changeRequests;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PeriodPage history(UUID employmentId, Kind kind, UUID periodId, int offset, int limit) {
        requirePeriodRead(kind);
        UUID company = tenants.requireCurrentTenant().companyId();
        var employment = employment(company, employmentId);
        if (periodId != null && periods.current(company, employmentId, kind, periodId).isEmpty()) {
            throw new TenantResourceNotFoundException("Employment period");
        }
        return new PeriodPage(today(), employment.endedOn(), periods.list(company, employmentId, kind, periodId, offset, limit + 1));
    }

    @Transactional(readOnly = true)
    public DeadlinePage overview(Kind kind, int offset, int limit) {
        Set<Kind> visible = Arrays.stream(Kind.values()).filter(candidate -> kind == null || candidate == kind)
                .filter(this::canRead).collect(Collectors.toUnmodifiableSet());
        if (visible.isEmpty()) {
            throw new AccessDeniedException("Você não tem permissão para ver nenhum tipo de prazo.");
        }
        LocalDate asOf = today();
        return new DeadlinePage(asOf, periods.deadlines(tenants.requireCurrentTenant().companyId(), visible, asOf, offset, limit + 1));
    }

    @Transactional
    public Mutation change(UUID employmentId, Kind kind, UUID periodId, PeriodChange change) {
        requirePeriodRead(kind);
        var mode = authorization.requireChangeAuthorization(module(kind), change.operation());
        validateRequest(change);
        var tenant = tenants.requireCurrentTenant();
        UUID company = tenant.companyId();
        var employment = lockEmployment(company, employmentId);
        var replay = periods.revision(company, employmentId, kind, periodId, change.expectedVersion() + 1)
                .filter(period -> matches(period, change, tenant.userId()));
        if (replay.isPresent()) {
            return new Mutation(replay.get(), null, today(), employment.endedOn());
        }
        var current = periods.current(company, employmentId, kind, periodId).orElse(null);
        var proposed = prepare(employment, kind, periodId, current, change, company, tenant.userId());
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            var request = changeRequests.createIdempotent(new CreateChangeRequestCommand(auditModule(kind),
                    ChangeRequestOperation.valueOf(change.operation().name()), ENTITY, periodId, change.expectedVersion(),
                    new ChangeRequestSnapshot(snapshot(employment, current), snapshot(employment, proposed)), change.reason()));
            return new Mutation(null, request.getId(), null, null);
        }
        persist(company, employment, proposed, null);
        return new Mutation(proposed, null, today(), employment.endedOn());
    }

    @Override
    public boolean supports(ChangeRequest request) {
        return ENTITY.equals(request.getEntityType())
                && (request.getModule() == AuditModule.VACATIONS || request.getModule() == AuditModule.NOTICE_PERIODS);
    }

    @Override
    public void apply(ChangeRequest request) {
        UUID company = request.getCompanyId();
        Kind kind = request.getModule() == AuditModule.VACATIONS ? Kind.VACATION : Kind.NOTICE_PERIOD;
        var data = request.getSnapshot().proposedData().values();
        UUID employmentId = UUID.fromString((String) data.get("employmentId"));
        var operation = ChangeOperation.valueOf(request.getOperation().name());
        var change = new PeriodChange(operation, request.getEntityVersion(),
                operation == ChangeOperation.CANCEL ? null : LocalDate.parse((String) data.get("startedOn")),
                operation == ChangeOperation.CANCEL ? null : LocalDate.parse((String) data.get("plannedEndOn")),
                (String) data.get("reason"));
        validateRequest(change);
        var employment = lockEmployment(company, employmentId);
        var current = periods.current(company, employmentId, kind, request.getEntityId()).orElse(null);
        var period = prepare(employment, kind, request.getEntityId(), current, change, company, request.getRequesterUserId());
        persist(company, employment, period, request.getId());
    }

    private void validateRequest(PeriodChange change) {
        if (change.expectedVersion() == Long.MAX_VALUE
                || change.operation() == ChangeOperation.CREATE && change.expectedVersion() != 0
                || change.operation() != ChangeOperation.CREATE && change.expectedVersion() == 0
                || change.operation() != ChangeOperation.CREATE && change.reason() == null) {
            throw badRequest("Informe uma revisão válida e o motivo da correção ou do cancelamento.");
        }
        boolean cancellation = change.operation() == ChangeOperation.CANCEL;
        if (cancellation ? change.startedOn() != null || change.plannedEndOn() != null
                : change.startedOn() == null || change.plannedEndOn() == null
                    || change.plannedEndOn().isBefore(change.startedOn())) {
            throw badRequest("O fim precisa ser depois do início. Ao cancelar, não informe datas.");
        }
    }

    private EmploymentPeriod prepare(EmployeeEmployment employment, Kind kind, UUID id, EmploymentPeriod current,
                                     PeriodChange change, UUID company, UUID author) {
        boolean creation = change.operation() == ChangeOperation.CREATE;
        if (current == null && !creation) {
            throw new TenantResourceNotFoundException("Employment period");
        }
        if (current != null && (creation || current.version() != change.expectedVersion()
                || current.operation() == ChangeOperation.CANCEL)) {
            throw conflict("O período está encerrado ou foi alterado por outra pessoa.");
        }
        if (employment.endedOn() != null) {
            throw conflict("O vínculo já terminou.");
        }
        boolean cancellation = change.operation() == ChangeOperation.CANCEL;
        LocalDate start = cancellation ? current.startedOn() : change.startedOn();
        LocalDate end = cancellation ? current.plannedEndOn() : change.plannedEndOn();
        if (start.isBefore(employment.startedOn())) {
            throw badRequest("O período não pode começar antes do vínculo.");
        }
        if (!cancellation && periods.conflicts(company, employment.id(), kind, id, start, end)) {
            throw conflict("O vínculo já tem um período administrativo nessas datas.");
        }
        return new EmploymentPeriod(id, change.expectedVersion() + 1, kind, change.operation(), start, end,
                change.reason(), author, clock.instant());
    }

    private void persist(UUID company, EmployeeEmployment employment, EmploymentPeriod period, UUID requestId) {
        periods.append(company, employment, period);
        var action = AuditAction.valueOf(period.operation().name());
        var metadata = requestId == null ? Map.<String, Object>of() : Map.<String, Object>of("changeRequestId", requestId);
        audit.recordDirectAction(auditModule(period.kind()), action, ENTITY, period.id(), null,
                Map.of("employmentId", employment.id(), "version", period.version()), metadata);
    }

    private AuditPayload snapshot(EmployeeEmployment employment, EmploymentPeriod period) {
        if (period == null) {
            return null;
        }
        Map<String, Object> data = new HashMap<>();
        data.put("employmentId", employment.id().toString());
        data.put("employeeId", employment.employeeId().toString());
        data.put("startedOn", period.startedOn().toString());
        data.put("plannedEndOn", period.plannedEndOn().toString());
        data.put("reason", period.reason());
        return new AuditPayload(data);
    }

    private boolean matches(EmploymentPeriod period, PeriodChange change, UUID actor) {
        return period.operation() == change.operation() && period.recordedByUserId().equals(actor)
                && Objects.equals(period.reason(), change.reason())
                && (change.operation() == ChangeOperation.CANCEL
                    || period.startedOn().equals(change.startedOn()) && period.plannedEndOn().equals(change.plannedEndOn()));
    }

    private EmployeeEmployment lockEmployment(UUID company, UUID id) {
        var employment = employment(company, id);
        if (!workforce.lockEmployee(company, employment.employeeId())) {
            throw new TenantResourceNotFoundException("Employment");
        }
        return employment(company, id);
    }

    private EmployeeEmployment employment(UUID company, UUID id) {
        return workforce.findEmployment(company, id).orElseThrow(() -> new TenantResourceNotFoundException("Employment"));
    }

    private void requirePeriodRead(Kind kind) {
        if (kind == Kind.CONTRACT_TERM) {
            throw badRequest("O prazo do contrato é alterado na própria tela dele.");
        }
        authorization.requirePermission(module(kind), AccessAction.READ);
    }

    private boolean canRead(Kind kind) {
        return kind == Kind.CONTRACT_TERM
                ? authorization.hasPermission(AccessModule.EMPLOYEES, AccessAction.VIEW_EMPLOYMENT_TERMS)
                : authorization.hasPermission(module(kind), AccessAction.READ);
    }

    private AccessModule module(Kind kind) {
        return kind == Kind.VACATION ? AccessModule.VACATIONS : AccessModule.NOTICE_PERIODS;
    }

    private AuditModule auditModule(Kind kind) {
        return AuditModule.valueOf(module(kind).name());
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(EmploymentDates.ZONE));
    }

    private ApiException badRequest(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message);
    }

    private ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }

    public record PeriodChange(ChangeOperation operation, long expectedVersion, LocalDate startedOn,
                               LocalDate plannedEndOn, String reason) {
        public PeriodChange {
            reason = reason == null || reason.isBlank() ? null : reason.strip();
        }
    }

    public record PeriodPage(LocalDate asOf, LocalDate endedOn, List<EmploymentPeriod> items) { }
    public record DeadlinePage(LocalDate asOf, List<Deadline> items) { }
    public record Mutation(EmploymentPeriod period, UUID changeRequestId, LocalDate asOf, LocalDate endedOn) { }
}
