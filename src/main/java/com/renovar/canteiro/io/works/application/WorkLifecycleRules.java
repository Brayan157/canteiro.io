package com.renovar.canteiro.io.works.application;

import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Regras de coerência da situação da obra.
 *
 * <ul>
 *   <li>Concluída ou Finalizada exige data de conclusão, que não pode estar no futuro.</li>
 *   <li>Rascunho, Aberta, Ativa e Suspensa não têm data de conclusão efetiva.</li>
 *   <li>Cancelada pode ter data de conclusão (encerramento), mas nunca no futuro.</li>
 *   <li>Obra cancelada é terminal: não pode ser editada nem reaberta.</li>
 *   <li>Nenhuma obra volta para Rascunho depois de sair dele.</li>
 *   <li>Finalizada só pode voltar para Concluída (reabertura controlada em dois passos).</li>
 * </ul>
 */
public final class WorkLifecycleRules {

    /** Data de negócio das obras: calendário do Brasil, não UTC. */
    public static final java.time.ZoneId BUSINESS_ZONE = java.time.ZoneId.of("America/Sao_Paulo");

    private static final Set<WorkStatus> CLOSED = EnumSet.of(WorkStatus.COMPLETED, WorkStatus.FINALIZED);
    private static final Set<WorkStatus> RUNNING = EnumSet.of(WorkStatus.DRAFT, WorkStatus.OPEN, WorkStatus.ACTIVE, WorkStatus.SUSPENDED);

    private WorkLifecycleRules() {
    }

    public static void requireCoherent(WorkStatus status, LocalDate completedOn, LocalDate today) {
        if (CLOSED.contains(status) && completedOn == null) {
            reject("WORK_COMPLETION_DATE_REQUIRED", "completedOn", "Informe a data de conclusão para concluir a obra.");
        }
        if (RUNNING.contains(status) && completedOn != null) {
            reject("WORK_COMPLETION_DATE_NOT_ALLOWED", "completedOn",
                    "Uma obra em andamento não pode ter data de conclusão. Remova a data ou conclua a obra.");
        }
        if (completedOn != null && completedOn.isAfter(today)) {
            reject("WORK_COMPLETION_DATE_IN_FUTURE", "completedOn", "A data de conclusão não pode ser no futuro.");
        }
    }

    public static void requireTransition(WorkStatus current, WorkStatus target) {
        if (current == WorkStatus.CANCELLED) {
            reject("WORK_CANCELLED_NOT_EDITABLE", "status", "Obra cancelada não pode ser alterada.");
        }
        if (current == target) {
            return;
        }
        if (target == WorkStatus.DRAFT) {
            reject("WORK_STATUS_TRANSITION_NOT_ALLOWED", "status", "A obra não pode voltar para Rascunho.");
        }
        if (current == WorkStatus.FINALIZED && target != WorkStatus.COMPLETED && target != WorkStatus.CANCELLED) {
            reject("WORK_STATUS_TRANSITION_NOT_ALLOWED", "status",
                    "Obra finalizada só pode voltar para Concluída antes de ser reaberta.");
        }
    }

    private static void reject(String reason, String field, String message) {
        throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message,
                List.of(new FieldViolation(field, message)), reason);
    }
}
