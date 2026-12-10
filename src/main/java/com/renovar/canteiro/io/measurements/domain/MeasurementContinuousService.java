package com.renovar.canteiro.io.measurements.domain;
import java.time.Instant;
import java.util.UUID;
public record MeasurementContinuousService(UUID id, UUID companyId, UUID measurementId, String serviceTitle,
        int sortOrder, String destinationAction, UUID contractServiceId, int lockVersion, Instant createdAt, Instant updatedAt) {
    public MeasurementContinuousService {
        if (companyId == null || measurementId == null || serviceTitle == null || serviceTitle.isBlank() || serviceTitle.trim().length() > 255)
            throw new IllegalArgumentException("Informe a medição e o título do serviço, com 1 a 255 caracteres.");
        serviceTitle = serviceTitle.trim();
        if (sortOrder < 1 || lockVersion < 0) throw new IllegalArgumentException("Ordem ou versão do serviço inválida.");
        if (destinationAction != null && !destinationAction.equals("CREATE_NEW_SERVICE") && !destinationAction.equals("ADD_TO_EXISTING_SERVICE"))
            throw new IllegalArgumentException("Ação de destino do serviço inválida.");
        if ("ADD_TO_EXISTING_SERVICE".equals(destinationAction) && contractServiceId == null)
            throw new IllegalArgumentException("Para um destino existente, informe contractServiceId.");
    }
    public MeasurementContinuousService destination(String action, UUID target) {
        return new MeasurementContinuousService(id, companyId, measurementId, serviceTitle, sortOrder, action, target, lockVersion, createdAt, updatedAt);
    }
}
