package com.renovar.canteiro.io.workforce.domain;

import java.time.LocalDate;
import java.time.ZoneId;

public final class EmploymentDates {
    public static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");

    private EmploymentDates() { }

    public enum Kind { CONTRACT_TERM, VACATION, NOTICE_PERIOD }

    public enum Status {
        NOT_RECORDED, NO_PLANNED_END, END_DATE_MISSING, SCHEDULED, IN_PROGRESS, ENDS_TODAY,
        END_PASSED, COMPLETED, CANCELLED, REVOKED, EMPLOYMENT_ENDED
    }

    public static Status contractStatus(EmployeeEmployment employment, EmploymentContractTerm term, LocalDate asOf) {
        if (employment.endedOn() != null) {
            return Status.EMPLOYMENT_ENDED;
        }
        if (term == null) {
            return Status.NOT_RECORDED;
        }
        if (term.contractType() == EmploymentContractTerm.ContractType.INDEFINITE) {
            return Status.NO_PLANNED_END;
        }
        return deadlineStatus(employment.startedOn(), term.plannedEndOn(), asOf);
    }

    public static Status deadlineStatus(LocalDate start, LocalDate end, LocalDate asOf) {
        if (end == null) {
            return Status.END_DATE_MISSING;
        }
        if (asOf.isBefore(start)) {
            return Status.SCHEDULED;
        }
        if (asOf.isAfter(end)) {
            return Status.END_PASSED;
        }
        return asOf.equals(end) ? Status.ENDS_TODAY : Status.IN_PROGRESS;
    }
}
