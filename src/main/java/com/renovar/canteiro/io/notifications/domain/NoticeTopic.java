package com.renovar.canteiro.io.notifications.domain;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;

import java.util.List;

/** Assunto do aviso e as permissões que a pessoa precisa ter, todas, para recebê-lo. */
public enum NoticeTopic {
    CONTRACT_END(new Permission(AccessModule.EMPLOYEES, AccessAction.VIEW_EMPLOYMENT_TERMS)),
    VACATION(read(AccessModule.VACATIONS)),
    HEALTH(new Permission(AccessModule.EMPLOYEES, AccessAction.VIEW_OCCUPATIONAL_HEALTH)),
    TRAINING(new Permission(AccessModule.EMPLOYEES, AccessAction.VIEW_TRAINING_RECORDS)),
    PAYABLE(read(AccessModule.PAYABLES)),
    RECEIVABLE(read(AccessModule.RECEIVABLES)),
    /** Abre a lista de pedidos. Cada pedido ainda exige poder aprovar a área dele. */
    APPROVAL(read(AccessModule.AUDIT)),
    WORK(read(AccessModule.WORKS)),
    MEASUREMENT_BILLING(read(AccessModule.MEASUREMENTS), read(AccessModule.BILLING)),
    INVOICE(read(AccessModule.BILLING), read(AccessModule.INVOICES));

    public record Permission(AccessModule module, AccessAction action) { }

    private final List<Permission> permissions;

    NoticeTopic(Permission... permissions) {
        this.permissions = List.of(permissions);
    }

    private static Permission read(AccessModule module) {
        return new Permission(module, AccessAction.READ);
    }

    public List<Permission> permissions() {
        return permissions;
    }
}
