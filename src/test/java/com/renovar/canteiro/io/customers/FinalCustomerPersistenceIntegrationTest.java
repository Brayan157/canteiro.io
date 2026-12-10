package com.renovar.canteiro.io.customers;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerType;
import com.renovar.canteiro.io.customers.application.FinalCustomerFilter;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FinalCustomerPersistenceIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private FinalCustomerRepository finalCustomerRepository;

    @Test
    void persistsFinalCustomersWithDocumentsUniqueInsideTheirTenant() {
        Company firstCompany = createCompany("10000000000100", "first@example.com");
        Company secondCompany = createCompany("20000000000100", "second@example.com");
        FinalCustomer firstCustomer = finalCustomerRepository.save(FinalCustomer.create(
                firstCompany.getId(), FinalCustomerType.LEGAL, "Final Customer", "12.345.678/0001-90"
        ));

        FinalCustomer sameDocumentInOtherTenant = finalCustomerRepository.save(FinalCustomer.create(
                secondCompany.getId(), FinalCustomerType.LEGAL, "Another Final Customer", "12.345.678/0001-90"
        ));

        assertEquals(firstCustomer.getId(), finalCustomerRepository
                .findByCompanyIdAndDocument(firstCompany.getId(), "12345678000190").orElseThrow().getId());
        assertTrue(finalCustomerRepository.findByIdAndCompanyId(firstCustomer.getId(), secondCompany.getId()).isEmpty());
        assertEquals(sameDocumentInOtherTenant.getId(), finalCustomerRepository
                .findByCompanyIdAndDocument(secondCompany.getId(), "12.345.678/0001-90").orElseThrow().getId());
    }

    @Test
    void preventsDuplicatingAFinalCustomerDocumentInsideTheSameTenant() {
        Company company = createCompany("30000000000100", "third@example.com");
        finalCustomerRepository.save(FinalCustomer.create(
                company.getId(), FinalCustomerType.INDIVIDUAL, "Ana Silva", "123.456.789-01"
        ));

        var duplicated = assertThrows(com.renovar.canteiro.io.shared.api.error.ApiException.class, () -> finalCustomerRepository.save(FinalCustomer.create(
                company.getId(), FinalCustomerType.INDIVIDUAL, "Ana Souza", "12345678901"
        )));
        org.junit.jupiter.api.Assertions.assertEquals(409, duplicated.getStatus().value());
    }

    @Test
    void filtersFinalCustomersByNameDocumentTypeAndStatusInsideTheirTenant() {
        Company company = createCompany("40000000000100", "filter-customer@example.com");
        Company otherCompany = createCompany("50000000000100", "filter-customer-other@example.com");
        FinalCustomer matching = finalCustomerRepository.save(FinalCustomer.create(
                company.getId(), FinalCustomerType.LEGAL, "Usina Horizonte", "12.345.678/0001-90"
        ));
        finalCustomerRepository.save(FinalCustomer.create(
                company.getId(), FinalCustomerType.INDIVIDUAL, "Ana Oliveira", "529.982.247-25"
        ));
        finalCustomerRepository.save(FinalCustomer.create(
                otherCompany.getId(), FinalCustomerType.LEGAL, "Usina Horizonte", "12.345.678/0001-90"
        ));

        var result = finalCustomerRepository.findByCompanyId(company.getId(),
                new FinalCustomerFilter("horiz", "12.345.678/0001", FinalCustomerType.LEGAL, true),
                org.springframework.data.domain.Pageable.unpaged());

        assertEquals(1, result.getTotalElements());
        assertEquals(matching.getId(), result.getContent().getFirst().getId());
        assertFalse(result.getContent().stream().anyMatch(customer -> customer.getCompanyId().equals(otherCompany.getId())));
    }

    private Company createCompany(String document, String email) {
        return companyRepository.save(Company.create(
                "Company " + document, null, document, email, null, null, null
        ));
    }
}
