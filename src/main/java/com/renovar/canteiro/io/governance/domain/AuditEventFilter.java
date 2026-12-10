package com.renovar.canteiro.io.governance.domain;

import java.time.Instant;
import java.util.UUID;

/** Filtros opcionais da consulta de auditoria; campos nulos não restringem. O período é [from, to). */
public record AuditEventFilter(
        UUID actorUserId,
        AuditModule module,
        AuditAction action,
        String entityType,
        UUID entityId,
        Instant from,
        Instant to
) {
    public static AuditEventFilter none() {
        return new AuditEventFilter(null, null, null, null, null, null, null);
    }
}
