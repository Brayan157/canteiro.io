package com.renovar.canteiro.io.workforce.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record EmploymentContractTerm(long employmentVersion, Operation operation, ContractType contractType,
                                     LocalDate plannedEndOn, UUID recordedByUserId, Instant recordedAt) {
    public enum Operation { RECORD, EXTEND, MAKE_INDEFINITE }

    public enum ContractType { INDEFINITE, FIXED_TERM, PROBATION }
}
