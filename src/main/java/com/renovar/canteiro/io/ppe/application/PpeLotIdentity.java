package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.ppe.domain.PpeItem;

import java.time.LocalDate;

/** O que está gravado no EPI recebido. O CA fica no lote porque o mesmo EPI pode chegar com outro CA na compra seguinte. */
public record PpeLotIdentity(String lotCode, String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn) {

    PpeLotIdentity normalized(PpeItem item, boolean requireCaExpiry) {
        PpeAccess.requirePlausible(caExpiresOn, manufacturerExpiresOn);
        String ca = PpeAccess.text(caNumber);
        if (!item.hasCa()) {
            if (ca != null || caExpiresOn != null) throw PpeAccess.invalid(item.name() + " está cadastrado como sem CA.");
        } else if (ca == null) {
            throw PpeAccess.invalid("Informe o número do CA de " + item.name() + ".");
        } else if (requireCaExpiry && caExpiresOn == null) {
            throw PpeAccess.invalid("Informe a validade do CA de " + item.name() + ".");
        }
        return new PpeLotIdentity(PpeAccess.text(lotCode), ca, caExpiresOn, manufacturerExpiresOn);
    }
}
