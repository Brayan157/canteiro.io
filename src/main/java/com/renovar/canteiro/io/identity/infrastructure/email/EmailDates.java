package com.renovar.canteiro.io.identity.infrastructure.email;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Expiry instants written for people: "16/12/2026 às 13:36 (horário de Brasília)". */
final class EmailDates {

    private static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm", Locale.forLanguageTag("pt-BR"));

    private EmailDates() {
    }

    static String expiry(Instant instant) {
        return FORMAT.format(instant.atZone(BRASILIA)) + " (horário de Brasília)";
    }
}
