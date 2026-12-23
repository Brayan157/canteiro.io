package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "One field that changes if the request is approved, ready for display")
public record ChangeRequestFieldResponse(
        @Schema(description = "Field name ready for display") String label,
        @Schema(description = "Value in the current record; null when empty or when the record does not exist yet", nullable = true) String currentValue,
        @Schema(description = "Value after approval; null when empty", nullable = true) String proposedValue
) {
    public static List<ChangeRequestFieldResponse> from(List<UndoHandler.Field> fields) {
        return fields == null ? null : fields.stream()
                .map(field -> new ChangeRequestFieldResponse(field.label(), field.currentValue(), field.restoredValue())).toList();
    }
}
