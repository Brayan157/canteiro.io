package com.renovar.canteiro.io.employees.domain;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.Category;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.HistoryScope;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EmployeeComplianceRepository {
    List<EmployeeComplianceRecord> list(UUID company, UUID employee, Category category, HistoryScope scope, int offset, int limit);

    void lockTrainingHistory(UUID company, UUID employee);

    Optional<EmployeeComplianceRecord> lockRecord(UUID company, UUID employee, Category category, UUID id);

    Optional<EmployeeComplianceRecord> findTrainingRenewal(UUID company, UUID employee, UUID previousId);

    void insert(UUID company, UUID employee, Category category, EmployeeComplianceRecord record);

    void correct(UUID company, UUID employee, Category category, EmployeeComplianceRecord record);

    boolean inactivate(UUID company, UUID employee, Category category, UUID id);

    boolean exists(UUID company, UUID employee, Category category, UUID id);
}
