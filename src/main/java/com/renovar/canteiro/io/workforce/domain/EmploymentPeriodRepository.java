package com.renovar.canteiro.io.workforce.domain;

import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface EmploymentPeriodRepository {
    Optional<EmploymentPeriod> current(UUID company, UUID employment, Kind kind, UUID period);

    Optional<EmploymentPeriod> revision(UUID company, UUID employment, Kind kind, UUID period, long version);

    List<EmploymentPeriod> list(UUID company, UUID employment, Kind kind, UUID period, int offset, int limit);

    void append(UUID company, EmployeeEmployment employment, EmploymentPeriod period);

    boolean conflicts(UUID company, UUID employment, Kind kind, UUID period, LocalDate start, LocalDate end);

    boolean preventsEnding(UUID company, UUID employment, LocalDate endedOn);

    List<Deadline> deadlines(UUID company, Set<Kind> kinds, LocalDate asOf, int offset, int limit);

    record Deadline(UUID employeeId, String employeeName, UUID employmentId, UUID periodId,
                    Kind kind, EmploymentContractTerm.ContractType contractType, LocalDate startedOn,
                    LocalDate plannedEndOn) { }
}
