package com.renovar.canteiro.io.ppe.domain;

import java.time.LocalDate;

/** Motivo que impede entregar as unidades de um lote. O saldo continua existindo. */
public enum PpeDeliveryBlock {
    CA_EXPIRED_AT_PURCHASE, MANUFACTURER_EXPIRED;

    public static PpeDeliveryBlock of(boolean purchased, LocalDate enteredOn, LocalDate caExpiresOn,
                                      LocalDate manufacturerExpiresOn, LocalDate today) {
        if (manufacturerExpiresOn != null && manufacturerExpiresOn.isBefore(today)) return MANUFACTURER_EXPIRED;
        if (purchased && caExpiresOn != null && caExpiresOn.isBefore(enteredOn)) return CA_EXPIRED_AT_PURCHASE;
        return null;
    }
}
