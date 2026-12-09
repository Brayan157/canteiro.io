package com.renovar.canteiro.io.shared.domain;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/**
 * Data de negócio ("hoje") de cada empresa, no fuso configurado na empresa (padrão America/Sao_Paulo).
 * Datas de auditoria continuam em Instant/UTC; somente o calendário de negócio usa este fuso.
 */
public interface BusinessCalendar {
    ZoneId DEFAULT_ZONE = ZoneId.of("America/Sao_Paulo");

    ZoneId zone(UUID companyId);

    LocalDate today(UUID companyId);

    LocalDate dateOf(UUID companyId, java.time.Instant instant);
}
