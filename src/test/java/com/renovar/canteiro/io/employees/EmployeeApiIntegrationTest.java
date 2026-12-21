package com.renovar.canteiro.io.employees;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.Permission;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.employees.domain.EmployeeRepository;
import com.renovar.canteiro.io.employees.infrastructure.persistence.EmployeePaymentAccountJpaEntity;
import com.renovar.canteiro.io.employees.infrastructure.persistence.EmployeePaymentAccountJpaRepository;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditEventRepository;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class EmployeeApiIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CompanyUserRepository companyUserRepository;
    @Autowired private PasswordHasher passwordHasher;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private UserRoleRepository userRoleRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private EmployeePaymentAccountJpaRepository paymentAccountRepository;
    @Autowired private AuditEventRepository auditEventRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void listUsesMinimalProjectionAndNewAuditSnapshotsExcludeSensitiveProfileValues() throws Exception {
        Company company = createCompany("minimal-list");
        Company other = createCompany("minimal-list-other");
        User manager = createUser(company, "minimal-list@example.com");
        User observer = createUser(company, "minimal-observer@example.com");
        User otherManager = createUser(other, "minimal-other@example.com");
        grant(manager, company, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT, AccessAction.READ);
        grant(observer, company, AccessAction.READ);
        grant(otherManager, other, AccessAction.CREATE_DIRECT, AccessAction.READ);
        String request = employeeRequestJson().replace("\"gender\":\"FEMALE\"", "\"gender\":\"FEMALE\",\"ethnicity\":\"WHITE\"");
        mockMvc.perform(post("/api/v1/company/employees").with(jwt().jwt(t -> t.subject(manager.getId().toString())))
                .contentType("application/json").content(request)).andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/company/employees").with(jwt().jwt(t -> t.subject(otherManager.getId().toString())))
                .contentType("application/json").content(request.replace("Ana da Silva", "Other tenant employee")))
                .andExpect(status().isCreated());
        UUID id = employeeRepository.findByCompanyId(company.getId(), org.springframework.data.domain.Pageable.unpaged())
                .getContent().getFirst().getId();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/v1/company/employees/{id}", id)
                .with(jwt().jwt(t -> t.subject(manager.getId().toString())))
                .contentType("application/json").content(request.replace("Montadora", "Encarregada")))
                .andExpect(status().isOk());
        String body = mockMvc.perform(get("/api/v1/company/employees").with(jwt().jwt(t -> t.subject(observer.getId().toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(id.toString()))
                .andExpect(jsonPath("$.items[0].jobTitle").value("Encarregada"))
                .andExpect(jsonPath("$.items[0].registrationNumber").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        var item = new tools.jackson.databind.ObjectMapper().readTree(body).path("items").get(0);
        for (String field : java.util.List.of("documentType", "documentNumber", "pisMasked", "phone", "birthDate", "gender",
                "ethnicity", "compensationFrequency", "compensationAmount", "storageKey")) {
            org.junit.jupiter.api.Assertions.assertFalse(item.has(field), field);
        }
        var events = auditEventRepository.findByCompanyId(company.getId(), org.springframework.data.domain.Pageable.unpaged())
                .getContent().stream().filter(e -> "Employee".equals(e.getEntityType())).toList();
        org.junit.jupiter.api.Assertions.assertEquals(2, events.size());
        for (var event : events) {
            var snapshots = new java.util.ArrayList<com.renovar.canteiro.io.governance.domain.AuditPayload>();
            if (event.getBeforeData() != null) snapshots.add(event.getBeforeData());
            snapshots.add(event.getAfterData());
            for (var snapshot : snapshots) {
                for (String field : java.util.List.of("gender", "ethnicity", "documentNumber", "pis", "birthDate", "phone", "compensationAmount")) {
                    org.junit.jupiter.api.Assertions.assertFalse(snapshot.values().containsKey(field), field);
                }
                org.junit.jupiter.api.Assertions.assertEquals(true, snapshot.values().get("hasDocument"));
            }
        }
    }

    @Test
    void listStillRequiresEmployeeReadPermission() throws Exception {
        Company company = createCompany("minimal-denied");
        User user = createUser(company, "minimal-denied@example.com");
        mockMvc.perform(get("/api/v1/company/employees").with(jwt().jwt(t -> t.subject(user.getId().toString()))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.correlationId").isNotEmpty());
    }

    @Test
    void createsEmployeeWithAnOperationalProfileWithoutEmailOrUserWhenAuthorized() throws Exception {
        Company company = createCompany("first");
        User manager = createUser(company, "manager-first@example.com");
        grant(manager, company, AccessAction.CREATE_DIRECT, AccessAction.READ);

        mockMvc.perform(post("/api/v1/company/employees")
                        .with(jwt().jwt(token -> token.subject(manager.getId().toString())))
                        .contentType("application/json")
                        .content("""
                                {"fullName":"Ana da Silva","preferredName":"Ana","jobTitle":"Montadora",
                                "department":"Operações","phone":"11999999999","registrationNumber":"MAT-001",
                                "documentType":"CPF","documentNumber":"529.982.247-25","birthDate":"1990-05-20",
                                "employmentType":"EMPLOYEE","employmentStartDate":"2025-02-03","currentlyEmployed":true,
                                "gender":"FEMALE","compensationFrequency":"MONTHLY","compensationAmount":"3500.00"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.employee.fullName").value("Ana da Silva"))
                .andExpect(jsonPath("$.employee.documentNumber").value("52998224725"))
                .andExpect(jsonPath("$.employee.compensationAmount").value("3500.00"))
                .andExpect(jsonPath("$.employee.userId").isEmpty());
    }

    @Test
    void preventsAUserFromAnotherTenantFromReadingEmployee() throws Exception {
        Company firstCompany = createCompany("second-first");
        Company secondCompany = createCompany("second-other");
        User firstManager = createUser(firstCompany, "manager-second-first@example.com");
        User otherManager = createUser(secondCompany, "manager-second-other@example.com");
        grant(firstManager, firstCompany, AccessAction.CREATE_DIRECT, AccessAction.READ);
        grant(otherManager, secondCompany, AccessAction.READ);

        mockMvc.perform(post("/api/v1/company/employees")
                        .with(jwt().jwt(token -> token.subject(firstManager.getId().toString())))
                        .contentType("application/json")
                        .content(employeeRequestJson()))
                .andExpect(status().isCreated());
        UUID employeeId = employeeRepository.findByCompanyId(firstCompany.getId(), org.springframework.data.domain.Pageable.unpaged())
                .getContent().getFirst().getId();

        mockMvc.perform(get("/api/v1/company/employees/{employeeId}", employeeId)
                        .with(jwt().jwt(token -> token.subject(otherManager.getId().toString()))))
                .andExpect(status().isNotFound());
    }

    @Test
    void preventsAnotherTenantFromManagingEmployeeAddressesOrPaymentReferences() throws Exception {
        Company firstCompany = createCompany("private-details-first");
        Company secondCompany = createCompany("private-details-other");
        User firstManager = createUser(firstCompany, "manager-private-details-first@example.com");
        User otherManager = createUser(secondCompany, "manager-private-details-other@example.com");
        grant(firstManager, firstCompany, AccessAction.CREATE_DIRECT, AccessAction.READ);
        grant(otherManager, secondCompany, AccessAction.CREATE_DIRECT, AccessAction.VIEW_PAYMENT_DETAILS);

        mockMvc.perform(post("/api/v1/company/employees")
                        .with(jwt().jwt(token -> token.subject(firstManager.getId().toString())))
                        .contentType("application/json")
                        .content(employeeRequestJson()))
                .andExpect(status().isCreated());
        UUID employeeId = employeeRepository.findByCompanyId(firstCompany.getId(), org.springframework.data.domain.Pageable.unpaged())
                .getContent().getFirst().getId();

        mockMvc.perform(post("/api/v1/company/employees/{employeeId}/addresses", employeeId)
                        .with(jwt().jwt(token -> token.subject(otherManager.getId().toString())))
                        .contentType("application/json")
                        .content("{\"street\":\"Rua A\",\"city\":\"São Paulo\",\"country\":\"BR\",\"primaryAddress\":true}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/company/employees/{employeeId}/payment-accounts", employeeId)
                        .with(jwt().jwt(token -> token.subject(firstManager.getId().toString())))
                        .contentType("application/json")
                        .content("{\"accountType\":\"PAYROLL\",\"accountNumber\":\"12345678\",\"accountCheckDigit\":\"1\"}"))
                .andExpect(status().isCreated());
        UUID paymentAccountId = paymentAccountRepository
                .findByCompanyIdAndEmployeeIdAndActiveTrueOrderByCreatedAtAsc(firstCompany.getId(), employeeId).getFirst().getId();

        mockMvc.perform(post("/api/v1/company/employees/{employeeId}/payment-accounts/{accountId}/payment-details/reveal",
                        employeeId, paymentAccountId)
                        .with(jwt().jwt(token -> token.subject(otherManager.getId().toString()))))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/company/employees/{employeeId}/payment-accounts", employeeId)
                        .with(jwt().jwt(token -> token.subject(otherManager.getId().toString())))
                        .contentType("application/json")
                        .content("{\"accountType\":\"PAYROLL\",\"accountNumber\":\"12345678\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void refusesRepeatedDocumentWithAClearMessageAndUnderageWorkers() throws Exception {
        Company company = createCompany("repeated-document");
        User manager = createUser(company, "manager-repeated-document@example.com");
        grant(manager, company, AccessAction.CREATE_DIRECT, AccessAction.READ);
        var auth = jwt().jwt(token -> token.subject(manager.getId().toString()));
        mockMvc.perform(post("/api/v1/company/employees").with(auth).contentType("application/json")
                .content(employeeRequestJson())).andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/company/employees").with(auth).contentType("application/json")
                        .content(employeeRequestJson().replace("Ana da Silva", "Outra Pessoa")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("EMPLOYEE_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.violations[0].field").value("documentNumber"))
                .andExpect(jsonPath("$.detail").value("Já existe um funcionário com este CPF nesta empresa."));

        String other = employeeRequestJson().replaceAll("529\\.?982\\.?247-?25", "111.444.777-35");
        String age17 = java.time.LocalDate.now().minusYears(17).toString();
        mockMvc.perform(post("/api/v1/company/employees").with(auth).contentType("application/json")
                        .content(other.replaceAll("\"birthDate\":\"[^\"]+\"", "\"birthDate\":\"" + age17 + "\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("EMPLOYEE_MINIMUM_AGE"))
                .andExpect(jsonPath("$.violations[0].field").value("birthDate"));
        mockMvc.perform(post("/api/v1/company/employees").with(auth).contentType("application/json")
                        .content(other.replaceAll("\"birthDate\":\"[^\"]+\"", "\"birthDate\":\"" + age17 + "\"")
                                .replace("\"employmentType\":\"EMPLOYEE\"", "\"employmentType\":\"APPRENTICE\"")))
                .andExpect(status().isCreated());
    }

    @Test
    void registersTheAdmissionOnceForWhoCanManageEmployments() throws Exception {
        Company company = createCompany("single-admission");
        User manager = createUser(company, "manager-single-admission@example.com");
        grant(manager, company, AccessAction.CREATE_DIRECT);
        grant(manager, company, AccessModule.WORKFORCE, AccessAction.MANAGE_USERS);
        mockMvc.perform(post("/api/v1/company/employees").with(jwt().jwt(token -> token.subject(manager.getId().toString())))
                .contentType("application/json").content(employeeRequestJson())).andExpect(status().isCreated());
        org.junit.jupiter.api.Assertions.assertEquals(1, jdbcTemplate.queryForObject("""
                select count(*) from employee_employment v join employee e on e.id = v.employee_id
                where e.company_id = ? and v.started_on = e.employment_start_date and v.ended_on is null
                """, Integer.class, company.getId()));
    }

    @Test
    void rejectsEmployeeWithoutAnIdentificationDocument() throws Exception {
        Company company = createCompany("document-required");
        User manager = createUser(company, "manager-document-required@example.com");
        grant(manager, company, AccessAction.CREATE_DIRECT);

        mockMvc.perform(post("/api/v1/company/employees")
                        .with(jwt().jwt(token -> token.subject(manager.getId().toString())))
                        .contentType("application/json")
                        .content("""
                                {"fullName":"Ana da Silva","jobTitle":"Montadora","birthDate":"1990-05-20",
                                "employmentType":"EMPLOYEE","employmentStartDate":"2025-02-03","currentlyEmployed":true,
                                "gender":"FEMALE","compensationFrequency":"MONTHLY","compensationAmount":"3500.00"}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void revealsCompletePaymentDetailsOnlyWithTheDedicatedPermissionAndAuditsTheConsultation() throws Exception {
        Company company = createCompany("payment-reveal");
        User manager = createUser(company, "manager-payment-reveal@example.com");
        User observer = createUser(company, "observer-payment-reveal@example.com");
        grant(manager, company, AccessAction.CREATE_DIRECT, AccessAction.VIEW_PAYMENT_DETAILS);
        grant(observer, company, AccessAction.READ);

        mockMvc.perform(post("/api/v1/company/employees")
                        .with(jwt().jwt(token -> token.subject(manager.getId().toString())))
                        .contentType("application/json")
                        .content(employeeRequestJson()))
                .andExpect(status().isCreated());
        UUID employeeId = employeeRepository.findByCompanyId(company.getId(), org.springframework.data.domain.Pageable.unpaged())
                .getContent().getFirst().getId();

        mockMvc.perform(post("/api/v1/company/employees/{employeeId}/payment-accounts", employeeId)
                        .with(jwt().jwt(token -> token.subject(manager.getId().toString())))
                        .contentType("application/json")
                        .content("""
                                {"bankName":"Banco Exemplo","bankCode":"999","branch":"0001",
                                "accountType":"PAYROLL","accountNumber":"12345678","accountCheckDigit":"X",
                                "pixKeyType":"EMAIL","pixKey":"ana@example.com",
                                "pixReceiverName":"Ana da Silva","pixReceiverCity":"São Paulo"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNumberMasked").value("***5678"))
                .andExpect(jsonPath("$.pixKeyMasked").value("***.com"));
        EmployeePaymentAccountJpaEntity account = paymentAccountRepository
                .findByCompanyIdAndEmployeeIdAndActiveTrueOrderByCreatedAtAsc(company.getId(), employeeId).getFirst();
        String revealUrl = "/api/v1/company/employees/" + employeeId + "/payment-accounts/" + account.getId()
                + "/payment-details/reveal";

        mockMvc.perform(post(revealUrl).with(jwt().jwt(token -> token.subject(observer.getId().toString()))))
                .andExpect(status().isForbidden());

        String revealBody = mockMvc.perform(post(revealUrl).with(jwt().jwt(token -> token.subject(manager.getId().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountNumber").value("12345678"))
                .andExpect(jsonPath("$.accountCheckDigit").value("X"))
                .andExpect(jsonPath("$.pixKey").value("ana@example.com"))
                .andExpect(jsonPath("$.pixCopyPaste").isNotEmpty())
                .andExpect(jsonPath("$.pixQrCode").value(org.hamcrest.Matchers.startsWith("data:image/png;base64,")))
                .andReturn().getResponse().getContentAsString();
        String payload = new tools.jackson.databind.ObjectMapper().readTree(revealBody).path("pixCopyPaste").asText();
        org.junit.jupiter.api.Assertions.assertTrue(payload.startsWith("000201"));
        org.junit.jupiter.api.Assertions.assertTrue(payload.contains("0014br.gov.bcb.pix"));
        org.junit.jupiter.api.Assertions.assertTrue(payload.contains("52040000"));
        org.junit.jupiter.api.Assertions.assertTrue(payload.contains("5303986"));
        org.junit.jupiter.api.Assertions.assertTrue(payload.contains("62070503***"));
        org.junit.jupiter.api.Assertions.assertFalse(hasTopLevelField(payload, "54"));
        org.junit.jupiter.api.Assertions.assertEquals(payload.substring(payload.length() - 4), crc16(payload.substring(0, payload.length() - 4)));
        org.junit.jupiter.api.Assertions.assertTrue(auditEventRepository.findByCompanyId(company.getId(),
                        org.springframework.data.domain.Pageable.unpaged()).getContent().stream()
                .anyMatch(event -> event.getAction() == AuditAction.VIEW_SENSITIVE
                        && "EmployeePaymentAccount".equals(event.getEntityType())
                        && !event.getMetadata().values().toString().contains("12345678")
                        && !event.getMetadata().values().toString().contains("ana@example.com")
                        && event.getBeforeData() == null && event.getAfterData() == null));
    }

    private static String employeeRequestJson() {
        return """
                {"fullName":"Ana da Silva","jobTitle":"Montadora","documentType":"CPF",
                "documentNumber":"529.982.247-25","birthDate":"1990-05-20","employmentType":"EMPLOYEE",
                "employmentStartDate":"2025-02-03","currentlyEmployed":true,"gender":"FEMALE",
                "compensationFrequency":"MONTHLY","compensationAmount":"3500.00"}
                """;
    }

    private static String crc16(String value) {
        int crc = 0xFFFF;
        for (byte current : value.getBytes(StandardCharsets.UTF_8)) {
            crc ^= (current & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return String.format(java.util.Locale.ROOT, "%04X", crc);
    }

    private static boolean hasTopLevelField(String payload, String expectedField) {
        int index = 0;
        while (index + 4 <= payload.length()) {
            String field = payload.substring(index, index + 2);
            if ("63".equals(field)) return false;
            int length = Integer.parseInt(payload.substring(index + 2, index + 4));
            if (expectedField.equals(field)) return true;
            index += 4 + length;
        }
        return false;
    }

    private void grant(User user, Company company, AccessAction... actions) {
        grant(user, company, AccessModule.EMPLOYEES, actions);
    }

    private void grant(User user, Company company, AccessModule module, AccessAction... actions) {
        Role role = roleRepository.save(Role.create(company.getId(), "Employee role " + UUID.randomUUID(), null));
        for (AccessAction action : actions) {
            Permission permission = permissionRepository.findByModuleAndAction(module, action).orElseThrow();
            rolePermissionRepository.save(RolePermission.create(role.getId(), permission.getId()));
        }
        userRoleRepository.save(UserRole.create(user.getId(), role.getId(), company.getId()));
    }

    private Company createCompany(String suffix) {
        return companyRepository.save(Company.create("Company " + suffix, null,
                Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()), suffix + "@example.com", null, null, null));
    }

    private User createUser(Company company, String email) {
        User user = User.create(email, UserType.COMPANY);
        user.activate(passwordHasher.hash("Canteiro#2026Seguro"), Instant.now());
        User persistedUser = userRepository.save(user);
        companyUserRepository.save(CompanyUser.create(persistedUser.getId(), company.getId()));
        return persistedUser;
    }
}
