package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeReturnDestination;
import com.renovar.canteiro.io.ppe.domain.PpeReturnReason;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Um ato com a pessoa. {@code previous} traz itens que ela já tinha; os outros saem do estoque. */
public record PpeHandoverCommand(UUID operationId, PpePersonType personType, UUID personId, UUID warehouseId, UUID workId, LocalDate occurredOn,
                                 List<Delivery> deliveries, List<Previous> previous, List<Returned> returns) {

    public record Delivery(UUID lotId, UUID costWorkId, boolean used, int quantity) { }

    public record Previous(UUID sizeId, int quantity, PpeLotIdentity identity) { }

    public record Returned(UUID itemId, int quantity, PpeReturnReason reason, PpeReturnDestination destination, String note) { }
}
