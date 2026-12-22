package com.renovar.canteiro.io.governance.api.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UndoAuditEventRequest(
        @NotBlank(message = "Informe o motivo para desfazer.") @Size(max = 500, message = "O motivo pode ter até 500 caracteres.") String reason
) {
}
