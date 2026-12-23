package com.renovar.canteiro.io.ppe.domain;

import java.time.Instant;
import java.util.UUID;

/** Alcance da pessoa: todos os almoxarifados ou só os das obras liberadas para ela. */
public record PpeScope(UUID companyId, UUID userId, boolean allWarehouses, Instant at) { }
