package com.renovar.canteiro.io.notifications.domain;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;

/** Assunto do aviso e a permissão que a pessoa precisa ter para recebê-lo. */
public enum NoticeTopic {
    CONTRACT_END(AccessModule.EMPLOYEES, AccessAction.VIEW_EMPLOYMENT_TERMS),
    VACATION(AccessModule.VACATIONS, AccessAction.READ),
    HEALTH(AccessModule.EMPLOYEES, AccessAction.VIEW_OCCUPATIONAL_HEALTH),
    TRAINING(AccessModule.EMPLOYEES, AccessAction.VIEW_TRAINING_RECORDS),
    PAYABLE(AccessModule.PAYABLES, AccessAction.READ),
    RECEIVABLE(AccessModule.RECEIVABLES, AccessAction.READ);

    private final AccessModule module;
    private final AccessAction action;

    NoticeTopic(AccessModule module, AccessAction action) {
        this.module = module;
        this.action = action;
    }

    public AccessModule module() {
        return module;
    }

    public AccessAction action() {
        return action;
    }
}
