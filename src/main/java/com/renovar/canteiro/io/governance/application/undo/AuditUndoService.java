package com.renovar.canteiro.io.governance.application.undo;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.governance.domain.AuditEvent;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Volta uma alteração de cadastro registrada na auditoria, sem apagar histórico nem sobrescrever mudança mais nova. */
@Service
public class AuditUndoService {
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final AuditUndoStore store;
    private final AuditUndoCipher cipher;
    private final AuditUndoCapture capture;
    private final Clock clock;
    private final Map<String, UndoHandler> handlers;

    public AuditUndoService(TenantContextHolder tenants, AccessAuthorizationService authorization, AuditUndoStore store,
                            AuditUndoCipher cipher, AuditUndoCapture capture, Clock clock, List<UndoHandler> handlers) {
        this.tenants = tenants;
        this.authorization = authorization;
        this.store = store;
        this.cipher = cipher;
        this.capture = capture;
        this.clock = clock;
        this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(UndoHandler::entityType, Function.identity()));
    }

    public enum Status { AVAILABLE, CHANGED_LATER, PENDING_APPROVAL, UNDONE }

    public record Preview(UUID auditEventId, Status status, boolean requiresApproval, Instant expiresAt,
                          List<UndoHandler.Field> fields) { }

    private record Plan(Map<String, Object> current, Map<String, Object> target, boolean changedLater) { }

    /** Situação dos eventos listados. Fica de fora o que não tem cópia ou que o usuário não pode alterar. */
    @Transactional(readOnly = true)
    public Map<UUID, Status> statuses(List<AuditEvent> events) {
        UUID companyId = tenants.requireCurrentTenant().companyId();
        Map<String, Boolean> permitted = new HashMap<>();
        Map<UUID, Status> result = new HashMap<>();
        for (var snapshot : store.findAll(companyId, events.stream().map(AuditEvent::getId).toList(), clock.instant())) {
            UndoHandler handler = handlers.get(snapshot.entityType());
            if (handler != null && permitted.computeIfAbsent(snapshot.entityType(), type -> handler.permitted())) {
                result.put(snapshot.eventId(), status(snapshot));
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public Preview preview(UUID eventId) {
        UUID companyId = requireAuditReader();
        var snapshot = store.findAll(companyId, List.of(eventId), clock.instant()).stream().findFirst()
                .orElseThrow(() -> new TenantResourceNotFoundException("Audit undo"));
        UndoHandler handler = requireHandler(snapshot);
        Plan plan = plan(handler, snapshot);
        ChangeAuthorizationMode mode = handler.authority(plan.current(), plan.target()).orElseThrow(AuditUndoService::denied);
        Status status = status(snapshot);
        if (status == Status.AVAILABLE && plan.changedLater()) status = Status.CHANGED_LATER;
        return new Preview(eventId, status, mode == ChangeAuthorizationMode.REQUEST_APPROVAL, snapshot.expiresAt(),
                status == Status.UNDONE ? List.of() : handler.describe(companyId, plan.current(), plan.target()));
    }

    /** Devolve a solicitação criada, ou nulo quando a alteração já voltou. */
    @Transactional
    public ChangeRequest undo(UUID eventId, String reason) {
        UUID companyId = requireAuditReader();
        var snapshot = store.lock(companyId, eventId, clock.instant())
                .orElseThrow(() -> new TenantResourceNotFoundException("Audit undo"));
        UndoHandler handler = requireHandler(snapshot);
        switch (status(snapshot)) {
            case UNDONE -> throw conflict("UNDO_ALREADY_DONE", "Esta alteração já foi desfeita.");
            case PENDING_APPROVAL -> throw conflict("UNDO_PENDING_APPROVAL", "Já existe um pedido para desfazer esta alteração aguardando aprovação.");
            default -> { }
        }
        Plan plan = plan(handler, snapshot);
        if (plan.changedLater()) throw changedLater();
        if (plan.current().equals(plan.target())) {
            throw conflict("UNDO_NOTHING_TO_RESTORE", "O registro já está como era antes desta alteração.");
        }
        ChangeRequest request = capture.undoing(eventId, reason.trim(),
                () -> handler.restore(snapshot.entityId(), plan.current(), plan.target(), reason.trim()));
        if (request != null) {
            capture.linkRequest(companyId, eventId, request.getId(), plan.current());
        }
        return request;
    }

    /** O pedido foi montado com o registro daquele momento; se ele mudou até a aprovação, aplicar apagaria a mudança nova. */
    @Transactional
    public void requireUnchangedSinceRequest(ChangeRequest request) {
        store.findByRequest(request.getCompanyId(), request.getId()).ifPresent(snapshot -> {
            var requested = cipher.decrypt(snapshot.companyId(), snapshot.eventId(), "request", snapshot.requestState());
            var current = handlers.get(snapshot.entityType()).currentState(snapshot.companyId(), snapshot.entityId());
            if (!requested.equals(current)) throw changedLater();
        });
    }

    @Transactional
    public int deleteExpired() {
        return store.deleteExpired(clock.instant());
    }

    private Plan plan(UndoHandler handler, AuditUndoStore.Snapshot snapshot) {
        var before = cipher.decrypt(snapshot.companyId(), snapshot.eventId(), "before", snapshot.beforeState());
        var after = cipher.decrypt(snapshot.companyId(), snapshot.eventId(), "after", snapshot.afterState());
        var current = handler.currentState(snapshot.companyId(), snapshot.entityId());
        Map<String, Object> target = new LinkedHashMap<>(current);
        boolean changedLater = false;
        for (String field : before.keySet()) {
            if (Objects.equals(before.get(field), after.get(field))) continue;
            if (Objects.equals(current.get(field), after.get(field))) {
                target.put(field, before.get(field));
            } else if (!handler.keepIfChangedLater().contains(field)) {
                changedLater = true;
                target.put(field, before.get(field));
            }
        }
        return new Plan(current, target, changedLater);
    }

    private static Status status(AuditUndoStore.Snapshot snapshot) {
        return snapshot.undone() ? Status.UNDONE : snapshot.pending() ? Status.PENDING_APPROVAL : Status.AVAILABLE;
    }

    private UUID requireAuditReader() {
        authorization.requirePermission(AccessModule.AUDIT, AccessAction.READ);
        return tenants.requireCurrentTenant().companyId();
    }

    private UndoHandler requireHandler(AuditUndoStore.Snapshot snapshot) {
        UndoHandler handler = handlers.get(snapshot.entityType());
        if (handler == null) throw new TenantResourceNotFoundException("Audit undo");
        if (!handler.permitted()) throw denied();
        return handler;
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Você não tem permissão para esta ação.");
    }

    private static ApiException changedLater() {
        return conflict("UNDO_CHANGED_LATER", "Este registro mudou de novo depois desta alteração. Para não apagar a mudança mais nova, desfaça primeiro a mais recente ou edite o cadastro.");
    }

    private static ApiException conflict(String reason, String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, List.of(), reason);
    }
}
