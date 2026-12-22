package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

public record AuditUndoResponse(
        ChangeAuthorizationMode authorizationMode,
        @Schema(description = "Pending request; null when the undo was applied", nullable = true) UUID changeRequestId
) {
}
