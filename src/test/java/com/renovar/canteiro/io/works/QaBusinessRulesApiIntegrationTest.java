package com.renovar.canteiro.io.works;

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
import com.renovar.canteiro.io.contracts.domain.Contract;
import com.renovar.canteiro.io.contracts.domain.ContractRepository;
import com.renovar.canteiro.io.contracts.domain.ContractService;
import com.renovar.canteiro.io.contracts.domain.ContractServiceRepository;
import com.renovar.canteiro.io.contracts.domain.ContractServiceStatus;
import com.renovar.canteiro.io.contracts.domain.ContractStatus;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerType;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserStatus;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkExecutionLocationType;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Correções de validação e regras de negócio do relatório de QA de 08/12/2026. */
@AutoConfigureMockMvc
class QaBusinessRulesApiIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private FinalCustomerRepository finalCustomerRepository;
    @Autowired private WorkRepository workRepository;
    @Autowired private ContractRepository contractRepository;
    @Autowired private ContractServiceRepository serviceRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CompanyUserRepository companyUserRepository;
    @Autowired private PasswordHasher passwordHasher;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private UserRoleRepository userRoleRepository;

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));

    // ---------- Obras ----------

    @Test
    void workCreationValidatesSizesInsteadOfFailingWith500() throws Exception {
        var f = fixture();
        mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                        .content(workBody(f.customer(), "x".repeat(256), null, "ACTIVE", null)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.violations[0].field").value("name"));
        mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                        .content(workBody(f.customer(), "Obra", "r".repeat(101), "ACTIVE", null)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.violations[0].field").value("reference"));
    }

    @Test
    void workStatusMustBeCoherentWithCompletionDate() throws Exception {
        var f = fixture();
        expectReason(mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                .content(workBody(f.customer(), "Obra", null, "COMPLETED", null))), "WORK_COMPLETION_DATE_REQUIRED");
        expectReason(mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                .content(workBody(f.customer(), "Obra", null, "COMPLETED", TODAY.plusDays(2)))), "WORK_COMPLETION_DATE_IN_FUTURE");
        expectReason(mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                .content(workBody(f.customer(), "Obra", null, "ACTIVE", TODAY))), "WORK_COMPLETION_DATE_NOT_ALLOWED");
        mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                        .content(workBody(f.customer(), "Obra histórica", null, "COMPLETED", TODAY.minusDays(1))))
                .andExpect(status().isCreated());
    }

    @Test
    void workTransitionsCannotReturnToDraftAndCancelledWorkIsNotEditable() throws Exception {
        var f = fixture();
        Work active = work(f, WorkStatus.ACTIVE, null);
        expectReason(mockMvc.perform(put("/api/v1/company/works/" + active.getId()).with(as(f.manager()))
                .contentType("application/json").content(workUpdate("DRAFT", null))), "WORK_STATUS_TRANSITION_NOT_ALLOWED");
        mockMvc.perform(put("/api/v1/company/works/" + active.getId()).with(as(f.manager()))
                .contentType("application/json").content(workUpdate("CANCELLED", null))).andExpect(status().isOk());
        expectReason(mockMvc.perform(put("/api/v1/company/works/" + active.getId()).with(as(f.manager()))
                .contentType("application/json").content(workUpdate("ACTIVE", null))), "WORK_CANCELLED_NOT_EDITABLE");
    }

    @Test
    void workReferenceIsUniquePerCompanyIgnoringCaseButNotAcrossCompanies() throws Exception {
        var f = fixture();
        mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                .content(workBody(f.customer(), "Obra A", "OB-01", "ACTIVE", null))).andExpect(status().isCreated());
        expectReason(mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                .content(workBody(f.customer(), "Obra B", " ob-01 ", "ACTIVE", null))), "WORK_REFERENCE_ALREADY_EXISTS");
        var other = fixture();
        mockMvc.perform(post("/api/v1/company/works").with(as(other.manager())).contentType("application/json")
                .content(workBody(other.customer(), "Obra C", "OB-01", "ACTIVE", null))).andExpect(status().isCreated());
    }

    @Test
    void customerLocationDoesNotStoreExecutionAddress() throws Exception {
        var f = fixture();
        String body = """
                {"finalCustomerId":"%s","name":"Obra","executionLocationType":"FINAL_CUSTOMER_LOCATION",
                 "executionAddress":"Rua Qualquer, 10","status":"ACTIVE"}
                """.formatted(f.customer().getId());
        mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.work.executionAddress").doesNotExist());
    }

    // ---------- Clientes ----------

    @Test
    void customerCanBeDeactivatedAndReactivatedAndInactiveCustomerBlocksNewWork() throws Exception {
        var f = fixture();
        String path = "/api/v1/company/customers/" + f.customer().getId();
        mockMvc.perform(patch(path + "/deactivate").with(as(f.manager()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.customer.active").value(false));
        expectReason(mockMvc.perform(patch(path + "/deactivate").with(as(f.manager()))), "CUSTOMER_ALREADY_INACTIVE");
        expectReason(mockMvc.perform(post("/api/v1/company/works").with(as(f.manager())).contentType("application/json")
                .content(workBody(f.customer(), "Obra", null, "ACTIVE", null))), "CUSTOMER_INACTIVE");
        mockMvc.perform(get("/api/v1/company/customers").param("active", "false").with(as(f.manager())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(f.customer().getId().toString()));
        mockMvc.perform(patch(path + "/reactivate").with(as(f.manager()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.customer.active").value(true));

        User reader = user(f.company());
        grant(reader, f.company(), AccessModule.CUSTOMERS, AccessAction.READ);
        mockMvc.perform(patch(path + "/deactivate").with(as(reader))).andExpect(status().isForbidden());
        var other = fixture();
        mockMvc.perform(patch(path + "/deactivate").with(as(other.manager()))).andExpect(status().isNotFound());
    }

    // ---------- Contratos e serviços ----------

    @Test
    void contractCreationValidatesSizesAndInitialStatus() throws Exception {
        var f = fixture();
        Work work = work(f, WorkStatus.ACTIVE, null);
        mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                        .content(contractBody(work, null, "x".repeat(256), "DRAFT", null, "ok")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.violations[0].field").value("name"));
        mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                        .content(contractBody(work, null, "Contrato", "DRAFT", null, "j".repeat(1001))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.violations[0].field").value("justification"));
        for (String status : java.util.List.of("COMPLETED", "FINALIZED")) {
            expectReason(mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                    .content(contractBody(work, null, "Contrato", status, null, "ok"))), "CONTRACT_CREATION_STATUS_NOT_ALLOWED");
        }
    }

    @Test
    void contractCannotReturnToDraftNorStartBeforeTheWork() throws Exception {
        var f = fixture();
        Work work = work(f, WorkStatus.ACTIVE, LocalDate.of(2026, 12, 1));
        expectReason(mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                .content(contractBody(work, null, "Contrato", "ACTIVE", LocalDate.of(2026, 11, 30), "ok"))), "CONTRACT_STARTS_BEFORE_WORK");
        Contract contract = contractRepository.save(Contract.create(f.company().getId(), work.getId(), null, "Contrato",
                ContractStatus.ACTIVE, null, null, null));
        expectReason(mockMvc.perform(put("/api/v1/company/contracts/" + contract.getId()).with(as(f.manager()))
                .contentType("application/json").content("{\"name\":\"Contrato\",\"status\":\"DRAFT\"}")),
                "CONTRACT_STATUS_TRANSITION_NOT_ALLOWED");
    }

    @Test
    void contractNumberIsUniquePerCompanyAndContractIdentifierFeedsReference() throws Exception {
        var f = fixture();
        Work first = work(f, WorkStatus.ACTIVE, null);
        Work second = work(f, WorkStatus.ACTIVE, null);
        mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                        .content("{\"workId\":\"%s\",\"contractIdentifier\":\"CT-77\",\"name\":\"Contrato\",\"status\":\"DRAFT\"}"
                                .formatted(first.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.contract.reference").value("CT-77"))
                .andExpect(jsonPath("$.contract.contractIdentifier").value("CT-77"));
        expectReason(mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                .content(contractBody(second, "ct-77", "Outro", "DRAFT", null, "ok"))), "CONTRACT_REFERENCE_ALREADY_EXISTS");
        expectReason(mockMvc.perform(post("/api/v1/company/contracts").with(as(f.manager())).contentType("application/json")
                .content("{\"workId\":\"%s\",\"contractIdentifier\":\"A\",\"reference\":\"B\",\"name\":\"C\",\"status\":\"DRAFT\"}"
                        .formatted(second.getId()))), "CONTRACT_NUMBER_MISMATCH");
    }

    @Test
    void serviceCannotBeCreatedCancelledNorDuplicateItsNameInTheContract() throws Exception {
        var f = fixture();
        Contract contract = activeContract(f);
        String path = "/api/v1/company/contracts/" + contract.getId() + "/services";
        expectReason(mockMvc.perform(post(path).with(as(f.manager())).contentType("application/json").content(serviceBody("Pintura", "CANCELLED"))),
                "SERVICE_CREATION_STATUS_NOT_ALLOWED");
        mockMvc.perform(post(path).with(as(f.manager())).contentType("application/json").content(serviceBody("Pintura", "ACTIVE")))
                .andExpect(status().isCreated());
        expectReason(mockMvc.perform(post(path).with(as(f.manager())).contentType("application/json").content(serviceBody(" pintura ", "ACTIVE"))),
                "SERVICE_NAME_ALREADY_EXISTS");
    }

    @Test
    void contractUpdateRequesterCanRequestServiceAndDiscountButNotApplyThem() throws Exception {
        var f = fixture();
        Contract contract = activeContract(f);
        ContractService service = serviceRepository.save(ContractService.create(f.company().getId(), contract.getId(), "Base", null,
                ContractServiceStatus.ACTIVE, new BigDecimal("1.0000"), new BigDecimal("100.00")));
        User requester = user(f.company());
        grant(requester, f.company(), AccessModule.CONTRACTS, AccessAction.READ, AccessAction.REQUEST_UPDATE);
        String path = "/api/v1/company/contracts/" + contract.getId() + "/services";
        mockMvc.perform(post(path).with(as(requester)).contentType("application/json").content(serviceBody("Novo", "ACTIVE")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.changeRequestId").isNotEmpty());
        mockMvc.perform(put(path + "/" + service.getId() + "/discount").with(as(requester)).contentType("application/json")
                        .content("{\"discountType\":\"FIXED\",\"discountValue\":\"10.00\",\"justification\":\"negociado\"}"))
                .andExpect(status().isAccepted());
        assertEquals(1, serviceRepository.findByContractIdAndCompanyId(contract.getId(), f.company().getId()).size());
        // Solicitar não concede cancelamento nem alçada direta.
        mockMvc.perform(put(path + "/" + service.getId() + "/status").with(as(requester)).contentType("application/json")
                .content("{\"status\":\"CANCELLED\"}")).andExpect(status().isForbidden());
        User outsider = user(f.company());
        grant(outsider, f.company(), AccessModule.CONTRACTS, AccessAction.READ);
        mockMvc.perform(post(path).with(as(outsider)).contentType("application/json").content(serviceBody("Outro", "ACTIVE")))
                .andExpect(status().isForbidden());

        // O solicitante acompanha as próprias solicitações sem AUDIT.READ.
        mockMvc.perform(get("/api/v1/company/change-requests").with(as(requester))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/company/change-requests/mine").with(as(requester))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].proposedData").doesNotExist());
        mockMvc.perform(get("/api/v1/company/change-requests/mine").with(as(outsider))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    // ---------- Papéis e usuários ----------

    @Test
    void duplicateRoleNameReturnsConflictEvenForInactiveRoleOrDifferentCase() throws Exception {
        var f = fixture();
        Role inactive = roleRepository.save(Role.create(f.company().getId(), "Encarregado", null));
        inactive.deactivate();
        roleRepository.save(inactive);
        mockMvc.perform(post("/api/v1/company/access/roles").with(as(f.manager())).contentType("application/json")
                        .content("{\"name\":\"ENCARREGADO\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("ROLE_NAME_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.detail").value("Já existe um papel com esse nome nesta empresa, inclusive entre os desativados."));
        var other = fixture();
        mockMvc.perform(post("/api/v1/company/access/roles").with(as(other.manager())).contentType("application/json")
                .content("{\"name\":\"Encarregado\"}")).andExpect(status().isCreated());
    }

    @Test
    void deactivatedUserCanBeReactivatedByUserManager() throws Exception {
        var f = fixture();
        User employee = user(f.company());
        mockMvc.perform(patch("/api/v1/company/access/users/" + employee.getId() + "/deactivate").with(as(f.manager())))
                .andExpect(status().isNoContent());
        assertEquals(UserStatus.INACTIVE, userRepository.findById(employee.getId()).orElseThrow().getStatus());
        mockMvc.perform(patch("/api/v1/company/access/users/" + employee.getId() + "/reactivate").with(as(f.manager())))
                .andExpect(status().isNoContent());
        assertEquals(UserStatus.ACTIVE, userRepository.findById(employee.getId()).orElseThrow().getStatus());
        expectReason(mockMvc.perform(patch("/api/v1/company/access/users/" + employee.getId() + "/reactivate").with(as(f.manager()))),
                "USER_NOT_INACTIVE");
        var other = fixture();
        mockMvc.perform(patch("/api/v1/company/access/users/" + employee.getId() + "/reactivate").with(as(other.manager())))
                .andExpect(status().isNotFound());
    }

    // ---------- Diário de Obra ----------

    @Test
    void diaryRulesForOwnerWithoutTeamMembership() throws Exception {
        var f = fixture();
        User owner = owner(f.company());
        grant(owner, f.company(), AccessModule.WORK_DIARY, AccessAction.READ, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT);
        grant(owner, f.company(), AccessModule.WORKFORCE, AccessAction.MANAGE_USERS);
        Work work = work(f, WorkStatus.ACTIVE, TODAY.minusDays(5));
        String base = "/api/v1/company/works/" + work.getId() + "/diary";
        mockMvc.perform(put(base + "/time-zone").with(as(owner)).contentType("application/json")
                .content("{\"timeZone\":\"America/Sao_Paulo\"}")).andExpect(status().isOk());

        // Fuso exige o escopo de equipe da obra para quem não é o dono.
        User manager = user(f.company());
        grant(manager, f.company(), AccessModule.WORKFORCE, AccessAction.MANAGE_USERS);
        mockMvc.perform(put(base + "/time-zone").with(as(manager)).contentType("application/json")
                .content("{\"timeZone\":\"America/Manaus\"}")).andExpect(status().isNotFound());

        expectReason(mockMvc.perform(post(base + "/" + TODAY.minusDays(6)).with(as(owner)).contentType("application/json")
                .content(diaryBody("[]", "[]", null))), "DIARY_DATE_BEFORE_WORK_START");
        expectReason(mockMvc.perform(post(base + "/" + TODAY.minusDays(1)).with(as(owner)).contentType("application/json")
                .content(diaryBody("[]", "[]", null))), "DIARY_EMPTY_DAY");

        Contract contract = contractRepository.save(Contract.create(f.company().getId(), work.getId(), null, "Contrato",
                ContractStatus.ACTIVE, null, null, null));
        ContractService cancelled = serviceRepository.save(ContractService.create(f.company().getId(), contract.getId(), "Cancelado", null,
                ContractServiceStatus.CANCELLED, new BigDecimal("1.0000"), new BigDecimal("10.00")));
        expectReason(mockMvc.perform(post(base + "/" + TODAY.minusDays(1)).with(as(owner)).contentType("application/json")
                .content(diaryBody(activity(cancelled.getId()), "[]", null))), "DIARY_SERVICE_CANCELLED");

        Work otherWork = work(f, WorkStatus.ACTIVE, null);
        Contract foreign = contractRepository.save(Contract.create(f.company().getId(), otherWork.getId(), null, "Outro",
                ContractStatus.ACTIVE, null, null, null));
        ContractService foreignService = serviceRepository.save(ContractService.create(f.company().getId(), foreign.getId(), "Fora", null,
                ContractServiceStatus.ACTIVE, new BigDecimal("1.0000"), new BigDecimal("10.00")));
        mockMvc.perform(post(base + "/" + TODAY.minusDays(1)).with(as(owner)).contentType("application/json")
                        .content(diaryBody(activity(foreignService.getId()), "[]", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("DIARY_SERVICE_NOT_IN_WORK"))
                .andExpect(jsonPath("$.detail").value("O serviço informado não pertence a um contrato desta obra."));

        mockMvc.perform(post(base + "/" + TODAY.minusDays(1)).with(as(owner)).contentType("application/json")
                .content(diaryBody("[]", "[]", "Chuva forte"))).andExpect(status().isCreated());
        mockMvc.perform(get(base + "/" + TODAY.minusDays(1)).with(as(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$.noExecutionReason").value("Chuva forte"));
        mockMvc.perform(get(base + "/operations").with(as(owner))).andExpect(status().isOk());
    }

    // ---------- Apoio ----------

    @Test
    void diaryListsWorkServicesWithoutPricesAndWithoutContractOrServicePermissions() throws Exception {
        var f = fixture();
        User owner = owner(f.company());
        grant(owner, f.company(), AccessModule.WORK_DIARY, AccessAction.READ);
        Work work = work(f, WorkStatus.ACTIVE, TODAY.minusDays(5));
        Contract contract = contractRepository.save(Contract.create(f.company().getId(), work.getId(), null, "Estrutura",
                ContractStatus.ACTIVE, null, null, null));
        ContractService active = serviceRepository.save(ContractService.create(f.company().getId(), contract.getId(), "Forma", null,
                ContractServiceStatus.ACTIVE, new BigDecimal("1.0000"), new BigDecimal("9876.54")));
        serviceRepository.save(ContractService.create(f.company().getId(), contract.getId(), "Cancelado", null,
                ContractServiceStatus.CANCELLED, new BigDecimal("1.0000"), new BigDecimal("10.00")));
        Contract foreign = contractRepository.save(Contract.create(f.company().getId(), work(f, WorkStatus.ACTIVE, null).getId(),
                null, "Outra obra", ContractStatus.ACTIVE, null, null, null));
        serviceRepository.save(ContractService.create(f.company().getId(), foreign.getId(), "Fora", null,
                ContractServiceStatus.ACTIVE, new BigDecimal("1.0000"), new BigDecimal("10.00")));
        String services = "/api/v1/company/works/" + work.getId() + "/diary/services";

        String body = mockMvc.perform(get(services).with(as(owner))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].serviceId").value(active.getId().toString()))
                .andExpect(jsonPath("$[0].serviceName").value("Forma"))
                .andExpect(jsonPath("$[0].contractId").value(contract.getId().toString()))
                .andExpect(jsonPath("$[0].contractName").value("Estrutura"))
                .andReturn().getResponse().getContentAsString();
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("9876"), "Sem preço na consulta do diário");

        User outsider = user(f.company());
        grant(outsider, f.company(), AccessModule.WORK_DIARY, AccessAction.READ);
        mockMvc.perform(get(services).with(as(outsider))).andExpect(status().isNotFound());
    }

    @Test
    void workGrantTellsWhenTheRoleDoesNotAllowTheOperation() throws Exception {
        var f = fixture();
        grant(f.manager(), f.company(), AccessModule.WORKFORCE, AccessAction.MANAGE_ROLES);
        Work work = work(f, WorkStatus.ACTIVE, TODAY.minusDays(5));
        User worker = user(f.company());
        String request = "{\"workId\":\"" + work.getId() + "\",\"userId\":\"" + worker.getId()
                + "\",\"operation\":\"READ\",\"startsAt\":\"" + Instant.now().minusSeconds(60) + "\"}";

        mockMvc.perform(post("/api/v1/company/workforce/grants").with(as(f.manager())).contentType("application/json")
                .content(request)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.roleAllowsOperation").value(false));

        grant(worker, f.company(), AccessModule.WORK_DIARY, AccessAction.READ);
        mockMvc.perform(get("/api/v1/company/workforce/grants").param("workId", work.getId().toString()).with(as(f.manager())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].grant.roleAllowsOperation").value(true));
    }

    private record Fixture(Company company, User manager, FinalCustomer customer) { }

    private Fixture fixture() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Company company = companyRepository.save(Company.create("Company " + suffix, null,
                Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()), suffix + "@example.com", null, null, null));
        User manager = user(company);
        grant(manager, company, AccessModule.WORKS, AccessAction.READ, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT, AccessAction.CANCEL_DIRECT);
        grant(manager, company, AccessModule.CONTRACTS, AccessAction.READ, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT);
        grant(manager, company, AccessModule.SERVICES, AccessAction.READ, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT);
        grant(manager, company, AccessModule.CUSTOMERS, AccessAction.READ, AccessAction.UPDATE_DIRECT, AccessAction.CANCEL_DIRECT);
        grant(manager, company, AccessModule.ROLES, AccessAction.READ, AccessAction.MANAGE_ROLES);
        grant(manager, company, AccessModule.USERS, AccessAction.READ, AccessAction.MANAGE_USERS);
        FinalCustomer customer = finalCustomerRepository.save(FinalCustomer.create(company.getId(), FinalCustomerType.LEGAL, "Cliente",
                "12" + "%012d".formatted(Math.floorMod(UUID.randomUUID().getLeastSignificantBits(), 1_000_000_000_000L))));
        return new Fixture(company, manager, customer);
    }

    private Work work(Fixture f, WorkStatus status, LocalDate startedOn) {
        return workRepository.save(Work.create(f.company().getId(), f.customer().getId(), "Obra", null,
                WorkExecutionLocationType.FINAL_CUSTOMER_LOCATION, null, status, startedOn, null, null));
    }

    private Contract activeContract(Fixture f) {
        return contractRepository.save(Contract.create(f.company().getId(), work(f, WorkStatus.ACTIVE, null).getId(), null,
                "Contrato", ContractStatus.ACTIVE, null, null, null));
    }

    private User user(Company company) {
        User user = User.create(UUID.randomUUID() + "@example.test", UserType.COMPANY);
        user.activate(passwordHasher.hash("Canteiro#2026Seguro"), Instant.now());
        User saved = userRepository.save(user);
        companyUserRepository.save(CompanyUser.create(saved.getId(), company.getId()));
        return saved;
    }

    private User owner(Company company) {
        User user = User.create(UUID.randomUUID() + "@example.test", UserType.COMPANY);
        user.activate(passwordHasher.hash("Canteiro#2026Seguro"), Instant.now());
        User saved = userRepository.save(user);
        companyUserRepository.save(CompanyUser.createInitialOwner(saved.getId(), company.getId()));
        return saved;
    }

    private void grant(User user, Company company, AccessModule module, AccessAction... actions) {
        Role role = roleRepository.save(Role.create(company.getId(), module + " role " + UUID.randomUUID(), null));
        for (AccessAction action : actions) {
            Permission permission = permissionRepository.findByModuleAndAction(module, action).orElseThrow();
            rolePermissionRepository.save(RolePermission.create(role.getId(), permission.getId()));
        }
        userRoleRepository.save(UserRole.create(user.getId(), role.getId(), company.getId()));
    }

    private static RequestPostProcessor as(User user) {
        return jwt().jwt(token -> token.subject(user.getId().toString()));
    }

    private static void expectReason(ResultActions result, String reason) throws Exception {
        result.andExpect(jsonPath("$.reason").value(reason));
        int code = result.andReturn().getResponse().getStatus();
        org.junit.jupiter.api.Assertions.assertTrue(code == 400 || code == 409, "status " + code + " for " + reason);
    }

    private static String workBody(FinalCustomer customer, String name, String reference, String status, LocalDate completedOn) {
        return """
                {"finalCustomerId":"%s","name":"%s",%s"executionLocationType":"PROVIDER_UNIT","status":"%s"%s}
                """.formatted(customer.getId(), name, reference == null ? "" : "\"reference\":\"" + reference + "\",", status,
                completedOn == null ? "" : ",\"completedOn\":\"" + completedOn + "\"");
    }

    private static String workUpdate(String status, LocalDate completedOn) {
        return """
                {"name":"Obra","executionLocationType":"FINAL_CUSTOMER_LOCATION","status":"%s"%s}
                """.formatted(status, completedOn == null ? "" : ",\"completedOn\":\"" + completedOn + "\"");
    }

    private static String contractBody(Work work, String reference, String name, String status, LocalDate startedOn, String justification) {
        return """
                {"workId":"%s",%s"name":"%s","status":"%s"%s,"justification":"%s"}
                """.formatted(work.getId(), reference == null ? "" : "\"reference\":\"" + reference + "\",", name, status,
                startedOn == null ? "" : ",\"startedOn\":\"" + startedOn + "\"", justification);
    }

    private static String serviceBody(String name, String status) {
        return "{\"name\":\"%s\",\"status\":\"%s\",\"quantity\":\"1.0000\",\"unitPrice\":\"100.00\"}".formatted(name, status);
    }

    private static String activity(UUID serviceId) {
        return "[{\"id\":\"%s\",\"serviceId\":\"%s\",\"description\":\"Execução\",\"entries\":[]}]".formatted(UUID.randomUUID(), serviceId);
    }

    private static String diaryBody(String activities, String occurrences, String noExecutionReason) {
        return "{\"operationId\":\"%s\",\"activities\":%s,\"occurrences\":%s%s}".formatted(UUID.randomUUID(), activities, occurrences,
                noExecutionReason == null ? "" : ",\"noExecutionReason\":\"" + noExecutionReason + "\"");
    }

    @SuppressWarnings("unused")
    private static void unused(MockHttpServletRequestBuilder ignored) {
        assertNull(null);
    }
}
