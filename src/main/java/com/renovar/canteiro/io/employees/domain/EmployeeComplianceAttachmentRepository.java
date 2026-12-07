package com.renovar.canteiro.io.employees.domain;

import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Scope;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Status;

import java.util.Optional;

public interface EmployeeComplianceAttachmentRepository {
    boolean lockRecord(Scope scope);

    Optional<EmployeeComplianceAttachment> find(Scope scope);

    void insert(Scope scope, EmployeeComplianceAttachment attachment);

    void updateStatus(Scope scope, Status status);
}
