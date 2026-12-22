package com.renovar.canteiro.io.governance.api;

import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.governance.api.request.UndoAuditEventRequest;
import com.renovar.canteiro.io.governance.api.response.AuditEventResponse;
import com.renovar.canteiro.io.governance.api.response.AuditUndoPreviewResponse;
import com.renovar.canteiro.io.governance.api.response.AuditUndoResponse;
import com.renovar.canteiro.io.governance.application.AuditEventQueryService;
import com.renovar.canteiro.io.governance.application.AuditPresentationService;
import com.renovar.canteiro.io.governance.application.undo.AuditUndoCapture;
import com.renovar.canteiro.io.governance.application.undo.AuditUndoService;
import com.renovar.canteiro.io.governance.domain.AuditPresentation;
import com.renovar.canteiro.io.governance.domain.AuditEvent;
import com.renovar.canteiro.io.shared.api.pagination.PageQuery;
import com.renovar.canteiro.io.shared.api.pagination.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/company/audit-events")
@RequiredArgsConstructor
@Tag(name = "Audit events")
public class AuditEventController {

    private static final Set<String> SORT_FIELDS = Set.of("occurredAt", "createdAt");
    private static final List<String> DEFAULT_SORT = List.of("occurredAt,desc");
    private static final Set<String> SAFE_METADATA_KEYS = Set.of("origin");

    private final AuditEventQueryService auditEventQueryService;
    private final AuditPresentationService auditPresentationService;
    private final AuditUndoService auditUndoService;

    @GetMapping
    @Operation(summary = "Lists the safe audit history for the authenticated company",
            description = "Requires AUDIT.READ. actorDisplayName is a safe, human-readable name; actorEmail is a separate contact field when available. Before and after data are intentionally never returned. Optional filters: actorUserId, module, action, entityType, entityId and from/to (inclusive dates in the company time zone).")
    public PageResponse<AuditEventResponse> findAll(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) List<String> sort,
            @RequestParam(required = false) java.util.UUID actorUserId,
            @RequestParam(required = false) com.renovar.canteiro.io.governance.domain.AuditModule module,
            @RequestParam(required = false) com.renovar.canteiro.io.governance.domain.AuditAction action,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) java.util.UUID entityId,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to
    ) {
        List<String> resolvedSort = sort == null || sort.isEmpty() ? DEFAULT_SORT : sort;
        var events = auditEventQueryService.findAll(actorUserId, module, action, entityType, entityId, from, to, new PageQuery(page, size, resolvedSort).toPageable(SORT_FIELDS));
        var undo = auditUndoService.statuses(events.getContent());
        return PageResponse.from(events, event -> toResponse(event, undo.get(event.getId())));
    }

    @GetMapping("/{eventId}/undo")
    @Operation(summary = "Compares the current record with the record after undoing an audited change",
            description = "Requires AUDIT.READ plus read and change authority over the record. Only registration changes made in the last 90 days have a stored copy; otherwise 404. Does not change anything.")
    public AuditUndoPreviewResponse previewUndo(@PathVariable UUID eventId) {
        return AuditUndoPreviewResponse.from(auditUndoService.preview(eventId));
    }

    @PostMapping("/{eventId}/undo")
    @Operation(summary = "Undoes an audited registration change by recording a new change",
            description = "Never deletes history. 200 when applied; 202 when the user can only request the change. 409 reasons: UNDO_CHANGED_LATER, UNDO_ALREADY_DONE, UNDO_PENDING_APPROVAL, UNDO_NOTHING_TO_RESTORE, UNDO_PRIMARY_UNAVAILABLE, or the rule of the record itself.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Undo applied"),
            @ApiResponse(responseCode = "202", description = "Undo waiting for approval; the record is unchanged"),
            @ApiResponse(responseCode = "409", description = "The record changed later or the undo is not possible", content = @Content)
    })
    public ResponseEntity<AuditUndoResponse> undo(@PathVariable UUID eventId, @Valid @RequestBody UndoAuditEventRequest request) {
        var pending = auditUndoService.undo(eventId, request.reason());
        return pending == null ? ResponseEntity.ok(new AuditUndoResponse(ChangeAuthorizationMode.DIRECT, null))
                : ResponseEntity.accepted().body(new AuditUndoResponse(ChangeAuthorizationMode.REQUEST_APPROVAL, pending.getId()));
    }

    private AuditEventResponse toResponse(AuditEvent auditEvent, AuditUndoService.Status undoStatus) {
        AuditPresentation presentation = auditPresentationService.resolveLegacy(auditEvent);
        return new AuditEventResponse(
                auditEvent.getId(),
                auditEvent.getOccurredAt(),
                auditEvent.getActorType(),
                auditEvent.getActorUserId(),
                presentation.actorDisplayName(),
                auditPresentationService.actorEmail(auditEvent),
                auditEvent.getModule(),
                auditEvent.getAction(),
                auditEvent.getEntityType(),
                auditEvent.getEntityId(),
                presentation.entityDisplayName(),
                presentation.entityDisplayReference(),
                presentation.summary(),
                presentation.origin(),
                presentation.supportContext(),
                presentation.correlationId(),
                safeMetadata(auditEvent),
                undoStatus,
                auditEvent.getMetadata().values().get(AuditUndoCapture.REASON) instanceof String reason ? reason : null
        );
    }

    private Map<String, Object> safeMetadata(AuditEvent auditEvent) {
        Map<String, Object> source = auditEvent.getMetadata().values();
        Map<String, Object> safeMetadata = new LinkedHashMap<>();
        SAFE_METADATA_KEYS.forEach(key -> {
            Object value = source.get(key);
            if (value instanceof String text && text.length() <= 100) {
                safeMetadata.put(key, text);
            }
        });
        return Map.copyOf(safeMetadata);
    }
}
