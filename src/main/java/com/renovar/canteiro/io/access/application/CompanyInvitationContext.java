package com.renovar.canteiro.io.access.application;

import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.identity.application.AccountActivationEmailSender.Invitation;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Names the inviting company and person for the activation email of the current tenant. */
@Component
@RequiredArgsConstructor
public class CompanyInvitationContext {

    private final TenantContextHolder tenantContextHolder;
    private final CompanyRepository companies;
    private final EmployeeRepository employees;

    public Invitation current() {
        var tenant = tenantContextHolder.requireCurrentTenant();
        String companyName = companies.findById(tenant.companyId())
                .map(company -> firstText(company.getTradeName(), company.getCorporateName()))
                .orElse(null);
        String inviterName = tenant.userId() == null ? null
                : employees.findByUserIdAndCompanyId(tenant.userId(), tenant.companyId())
                        .map(employee -> firstText(employee.getPreferredName(), employee.getFullName()))
                        .orElse(null);
        return new Invitation(companyName, inviterName);
    }

    private static String firstText(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) return preferred.trim();
        return fallback == null || fallback.isBlank() ? null : fallback.trim();
    }
}
