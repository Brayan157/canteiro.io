package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.governance.application.undo.AuditUndoService;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "Comparison between the current record and the record after undoing the audited change")
public record AuditUndoPreviewResponse(
        UUID auditEventId,
        @Schema(description = "CHANGED_LATER means a newer change touched the same fields, so the undo is refused") AuditUndoService.Status status,
        @Schema(description = "When true, POST creates a change request (202) instead of applying") boolean requiresApproval,
        Instant expiresAt,
        List<Field> fields
) {
    @Schema(name = "AuditUndoFieldResponse")
    public record Field(
            @Schema(description = "Field name ready for display") String label,
            @Schema(description = "Current value ready for display; null when empty", nullable = true) String currentValue,
            @Schema(description = "Value after undoing, ready for display; null when empty", nullable = true) String restoredValue,
            @Schema(description = "MODULE.ACTION, only when the field is a role permission", nullable = true) String permissionCode
    ) {
    }

    public static AuditUndoPreviewResponse from(AuditUndoService.Preview preview) {
        return new AuditUndoPreviewResponse(preview.auditEventId(), preview.status(), preview.requiresApproval(), preview.expiresAt(),
                preview.fields().stream().map(field -> new Field(field.label(), field.currentValue(), field.restoredValue(),
                        field.permissionCode())).toList());
    }
}
