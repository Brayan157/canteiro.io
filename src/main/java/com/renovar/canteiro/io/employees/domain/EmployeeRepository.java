package com.renovar.canteiro.io.employees.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.renovar.canteiro.io.employees.application.EmployeeFilter;

import java.util.Optional;
import java.util.UUID;

public interface EmployeeRepository {
    Employee save(Employee employee);
    Optional<Employee> findByIdAndCompanyId(UUID id, UUID companyId);
    boolean existsByIdAndCompanyId(UUID id, UUID companyId);
    Optional<Employee> findByUserIdAndCompanyId(UUID userId, UUID companyId);
    Optional<String> findFullNameByUserIdAndCompanyId(UUID userId, UUID companyId);
    Page<Employee> findByCompanyId(UUID companyId, EmployeeFilter filter, Pageable pageable);

    /** Documentos, PIS e matrículas já usados nesta empresa; outras empresas não contam. */
    EmployeeIdentifiers findIdentifiers(UUID companyId);

    /** Grava já o que está pendente, para consultas por SQL direto na mesma transação enxergarem. */
    void flush();

    record EmployeeIdentifiers(java.util.Set<String> documents, java.util.Set<String> pis, java.util.Set<String> registrationNumbers) {
        public static String documentKey(EmployeeDocumentType type, String number) {
            return type + ":" + number;
        }
    }

    default Page<Employee> findByCompanyId(UUID companyId, Pageable pageable) {
        return findByCompanyId(companyId,
                new EmployeeFilter(null, null, null, null, null, null, null, null, null, null), pageable);
    }
}
