package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.ppe.application.PpeHandoverService.HandoverView;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.Person;
import com.renovar.canteiro.io.ppe.domain.PpeSheetContent;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/** Ficha de controle de EPI. Cada pessoa em página própria, sem CPF, salário, saúde ou valores. */
public interface PpeSheetPdfGenerator {
    /** {@code signature} busca o desenho de um ato na hora de usar, para não segurar todos na memória. */
    byte[] render(Document document, Function<UUID, byte[]> signature) throws IOException;

    record Document(String companyName, byte[] logo, boolean receipt, PpeSheetContent content, LocalDate from, LocalDate through, LocalDate issuedOn, ZoneId zone,
                    List<Sheet> sheets) { }

    record Sheet(Person person, List<HandoverView> handovers) { }
}
