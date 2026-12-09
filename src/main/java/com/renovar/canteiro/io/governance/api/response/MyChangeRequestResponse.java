package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.governance.domain.ChangeRequestStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

@Schema(description = "Situação de uma solicitação feita pelo próprio usuário. Não inclui os dados propostos nem os anteriores.")
public record MyChangeRequestResponse(
        UUID id,
        AuditModule module,
        ChangeRequestOperation operation,
        String entityType,
        UUID entityId,
        ChangeRequestStatus status,
        String justification,
        @Schema(description = "Motivo informado pelo aprovador; obrigatório na rejeição.") String decisionReason,
        Instant decidedAt,
        Instant createdAt
) {
    public static MyChangeRequestResponse from(ChangeRequest request) {
        return new MyChangeRequestResponse(request.getId(), request.getModule(), request.getOperation(), request.getEntityType(),
                request.getEntityId(), request.getStatus(), request.getJustification(), request.getDecisionReason(),
                request.getDecidedAt(), request.getCreatedAt());
    }
}
