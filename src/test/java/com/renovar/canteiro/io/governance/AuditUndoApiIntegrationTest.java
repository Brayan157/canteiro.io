package com.renovar.canteiro.io.governance;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.governance.application.undo.AuditUndoService;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class AuditUndoApiIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String AUDIT = "/api/v1/company/audit-events";
    private static final String CUSTOMERS = "/api/v1/company/customers";
    private static final String REASON = "{\"reason\":\"Alterado por engano\"}";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordHasher passwords;
    @Autowired private AuditUndoService undoService;
    @Autowired private CompanyRepository companies;
    @Autowired private UserRepository users;
    @Autowired private CompanyUserRepository companyUsers;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private RolePermissionRepository rolePermissions;
    @Autowired private UserRoleRepository userRoles;

    private Company company;
    private User manager;

    @BeforeEach
    void setUp() {
        company = company();
        manager = manager(company);
    }

    @Test
    void restoresAnEditedCustomerKeepsHistoryAndCanUndoTheUndo() throws Exception {
        String id = customer("Construtora Antiga", "01234567000139");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Construtora Errada", "11222333000181")).andExpect(status().isOk());
        String event = latest("FinalCustomer");

        send(manager, HttpMethod.GET, AUDIT + "?entityType=FinalCustomer", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].undoStatus").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[1].action").value("CREATE"))
                .andExpect(jsonPath("$.items[1].undoStatus").isEmpty());
        send(manager, HttpMethod.GET, AUDIT + "/" + event + "/undo", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.requiresApproval").value(false))
                .andExpect(jsonPath("$.fields.length()").value(2))
                .andExpect(jsonPath("$.fields[0].label").value("Nome"))
                .andExpect(jsonPath("$.fields[0].currentValue").value("Construtora Errada"))
                .andExpect(jsonPath("$.fields[0].restoredValue").value("Construtora Antiga"));
        send(manager, HttpMethod.POST, AUDIT + "/" + event + "/undo", "{\"reason\":\" \"}").andExpect(status().isBadRequest());
        undo(event).andExpect(status().isOk()).andExpect(jsonPath("$.authorizationMode").value("DIRECT"));

        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Construtora Antiga"))
                .andExpect(jsonPath("$.document").value("01234567000139"));
        send(manager, HttpMethod.GET, AUDIT + "?entityType=FinalCustomer", null).andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items[0].summary").value(org.hamcrest.Matchers.containsString("desfez uma alteração em Construtora Antiga")))
                .andExpect(jsonPath("$.items[0].undoReason").value("Alterado por engano"))
                .andExpect(jsonPath("$.items[0].undoStatus").value("AVAILABLE"))
                .andExpect(jsonPath("$.items[1].undoStatus").value("UNDONE"));
        undo(event).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("UNDO_ALREADY_DONE"));

        undo(latest("FinalCustomer")).andExpect(status().isOk());
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Construtora Errada"));
    }

    @Test
    void refusesOnlyWhenTheSameFieldChangedLaterAndKeepsOtherNewerFields() throws Exception {
        String id = customer("Nome A", "01234567000139");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome B", "01234567000139")).andExpect(status().isOk());
        String renamed = latest("FinalCustomer");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome B", "11222333000181")).andExpect(status().isOk());
        undo(renamed).andExpect(status().isOk());
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Nome A"))
                .andExpect(jsonPath("$.document").value("11222333000181"));

        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome C", "11222333000181")).andExpect(status().isOk());
        String old = latest("FinalCustomer");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome D", "11222333000181")).andExpect(status().isOk());
        send(manager, HttpMethod.GET, AUDIT + "/" + old + "/undo", null).andExpect(jsonPath("$.status").value("CHANGED_LATER"));
        undo(old).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("UNDO_CHANGED_LATER"));
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Nome D"));
    }

    @Test
    void bringsBackDeactivatedCustomerContactAndAddressWithThePrimaryPosition() throws Exception {
        String id = customer("Cliente", "01234567000139");
        send(manager, HttpMethod.PATCH, CUSTOMERS + "/" + id + "/deactivate", "{}").andExpect(status().isOk());
        undo(latest("FinalCustomer")).andExpect(status().isOk());
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.active").value(true));

        String contacts = CUSTOMERS + "/" + id + "/contacts";
        send(manager, HttpMethod.POST, contacts, "{\"name\":\"Ana\",\"phone\":\"11999990000\",\"primaryContact\":true}").andExpect(status().isCreated());
        String ana = latestEntity("FinalCustomerContact");
        send(manager, HttpMethod.DELETE, contacts + "/" + ana, null).andExpect(status().isNoContent());
        undo(latest("FinalCustomerContact")).andExpect(status().isOk());
        send(manager, HttpMethod.GET, contacts, null).andExpect(jsonPath("$[0].name").value("Ana"))
                .andExpect(jsonPath("$[0].phone").value("11999990000")).andExpect(jsonPath("$[0].primaryContact").value(true));
        send(manager, HttpMethod.GET, AUDIT + "?entityType=FinalCustomerContact", null)
                .andExpect(jsonPath("$.items[0].entityDisplayName").value("Contato Ana do cliente Cliente"));

        // Trocar o principal tira a posição de Ana; desfazer devolve.
        send(manager, HttpMethod.POST, contacts, "{\"name\":\"Bia\",\"email\":\"bia@example.com\",\"primaryContact\":false}").andExpect(status().isCreated());
        String bia = latestEntity("FinalCustomerContact");
        send(manager, HttpMethod.PUT, contacts + "/" + bia + "/primary", null).andExpect(status().isOk());
        undo(latest("FinalCustomerContact")).andExpect(status().isOk());
        send(manager, HttpMethod.GET, contacts, null).andExpect(jsonPath("$[0].name").value("Ana"))
                .andExpect(jsonPath("$[0].primaryContact").value(true)).andExpect(jsonPath("$[1].primaryContact").value(false));

        // Se outro principal foi escolhido depois, ele fica.
        send(manager, HttpMethod.DELETE, contacts + "/" + ana, null).andExpect(status().isNoContent());
        String removal = latest("FinalCustomerContact");
        send(manager, HttpMethod.PUT, contacts + "/" + bia + "/primary", null).andExpect(status().isOk());
        undo(removal).andExpect(status().isOk());
        send(manager, HttpMethod.GET, contacts, null).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Bia")).andExpect(jsonPath("$[1].primaryContact").value(false));

        String addresses = CUSTOMERS + "/" + id + "/addresses";
        String address = "{\"street\":\"%s\",\"city\":\"Santos\",\"state\":\"SP\",\"country\":\"BR\",\"primaryAddress\":true}";
        send(manager, HttpMethod.POST, addresses, address.formatted("Rua Certa")).andExpect(status().isCreated());
        String addressId = latestEntity("FinalCustomerAddress");
        send(manager, HttpMethod.PUT, addresses + "/" + addressId, address.formatted("Rua Errada")).andExpect(status().isOk());
        undo(latest("FinalCustomerAddress")).andExpect(status().isOk());
        send(manager, HttpMethod.DELETE, addresses + "/" + addressId, null).andExpect(status().isNoContent());
        undo(latest("FinalCustomerAddress")).andExpect(status().isOk());
        send(manager, HttpMethod.GET, addresses, null).andExpect(jsonPath("$[0].street").value("Rua Certa"))
                .andExpect(jsonPath("$[0].primaryAddress").value(true));
    }

    @Test
    void reopensAWorkCancelledByMistakeWithoutOpeningTheOrdinaryEdit() throws Exception {
        String customerId = customer("Cliente", "01234567000139");
        String work = "{\"finalCustomerId\":\"" + customerId + "\",\"name\":\"Obra Centro\",\"reference\":\"OB-1\","
                + "\"executionLocationType\":\"FINAL_CUSTOMER_LOCATION\",\"startedOn\":\"2026-01-10\",\"status\":\"%s\"}";
        send(manager, HttpMethod.POST, "/api/v1/company/works", work.formatted("ACTIVE")).andExpect(status().isCreated());
        String path = "/api/v1/company/works/" + latestEntity("Work");
        send(manager, HttpMethod.PUT, path, work.formatted("CANCELLED")).andExpect(status().isOk());
        send(manager, HttpMethod.PUT, path, work.formatted("ACTIVE")).andExpect(status().isConflict());

        String event = latest("Work");
        send(manager, HttpMethod.GET, AUDIT + "/" + event + "/undo", null).andExpect(jsonPath("$.fields.length()").value(1))
                .andExpect(jsonPath("$.fields[0].currentValue").value("Cancelada")).andExpect(jsonPath("$.fields[0].restoredValue").value("Ativa"));
        undo(event).andExpect(status().isOk());
        send(manager, HttpMethod.GET, path, null).andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.startedOn").value("2026-01-10"));
    }

    @Test
    void bringsBackASupplierUnlessItsDocumentIsAlreadyInUse() throws Exception {
        String suppliers = "/api/v1/company/suppliers";
        String body = "{\"name\":\"Areia Boa\",\"document\":\"11222333000181\",\"contactName\":\"Leo\"}";
        send(manager, HttpMethod.POST, suppliers, body).andExpect(status().isCreated());
        String id = latestEntity("Supplier");
        send(manager, HttpMethod.DELETE, suppliers + "/" + id + "?expectedVersion=0", null).andExpect(status().isNoContent());
        String event = latest("Supplier");
        send(manager, HttpMethod.POST, suppliers, body).andExpect(status().isCreated());
        String duplicate = latestEntity("Supplier");
        undo(event).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("SUPPLIER_DOCUMENT_ALREADY_EXISTS"));
        send(manager, HttpMethod.DELETE, suppliers + "/" + duplicate + "?expectedVersion=0", null).andExpect(status().isNoContent());
        undo(event).andExpect(status().isOk());
        send(manager, HttpMethod.GET, suppliers + "/" + id, null).andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.contactName").value("Leo"));
    }

    @Test
    void restoresEmployeeSensitiveFieldsFromAnEncryptedCopyOnly() throws Exception {
        String employee = """
                {"fullName":"Carlos Pedreiro","jobTitle":"%s","documentType":"CPF","documentNumber":"52998224725","pis":"12056412878",
                 "birthDate":"1990-01-20","employmentType":"EMPLOYEE","employmentStartDate":"2024-01-02","currentlyEmployed":true,
                 "gender":"MALE","compensationAmount":"%s","compensationFrequency":"MONTHLY"}""";
        send(manager, HttpMethod.POST, "/api/v1/company/employees", employee.formatted("Pedreiro", "3500.00")).andExpect(status().isCreated());
        String path = "/api/v1/company/employees/" + latestEntity("Employee");
        send(manager, HttpMethod.PUT, path, employee.formatted("Servente", "350.00")).andExpect(status().isOk());
        String event = latest("Employee");

        var stored = jdbc.queryForMap("select before_state, after_state from audit_undo_snapshot where audit_event_id = ?::uuid", event);
        assertThat(stored.values().toString()).doesNotContain("Pedreiro", "3500", "52998224725");
        assertThat(jdbc.queryForObject("select concat(before_data, after_data, metadata) from audit_event where id = ?::uuid", String.class, event))
                .doesNotContain("52998224725", "3500", "350.00");

        send(manager, HttpMethod.GET, AUDIT + "/" + event + "/undo", null).andExpect(jsonPath("$.fields.length()").value(2))
                .andExpect(jsonPath("$.fields[1].label").value("Remuneração"))
                .andExpect(jsonPath("$.fields[1].restoredValue").value(org.hamcrest.Matchers.containsString("3.500,00")));
        undo(event).andExpect(status().isOk());
        send(manager, HttpMethod.GET, path, null).andExpect(jsonPath("$.jobTitle").value("Pedreiro"))
                .andExpect(jsonPath("$.compensationAmount").value("3500.00")).andExpect(jsonPath("$.documentNumber").value("52998224725"));

        // Ver a auditoria e editar clientes não abre dados de funcionário.
        User auditor = user(company, false);
        grant(auditor, company, AccessModule.AUDIT, AccessAction.READ);
        grant(auditor, company, AccessModule.CUSTOMERS, AccessAction.READ, AccessAction.UPDATE_DIRECT);
        String later = latest("Employee");
        send(auditor, HttpMethod.GET, AUDIT + "?entityType=Employee", null).andExpect(jsonPath("$.items[0].undoStatus").isEmpty());
        send(auditor, HttpMethod.GET, AUDIT + "/" + later + "/undo", null).andExpect(status().isForbidden());
        send(auditor, HttpMethod.POST, AUDIT + "/" + later + "/undo", REASON).andExpect(status().isForbidden());
    }

    @Test
    void restoresRolesPermissionsAndAssignmentsWithinTheDelegationLimits() throws Exception {
        String access = "/api/v1/company/access";
        send(manager, HttpMethod.POST, access + "/roles", "{\"name\":\"Escritório\",\"description\":\"Apoio\"}").andExpect(status().isCreated());
        String role = latestEntity("Role");
        String read = permissions.findByModuleAndAction(AccessModule.CUSTOMERS, AccessAction.READ).orElseThrow().getId().toString();
        User worker = user(company, false);
        send(manager, HttpMethod.PUT, access + "/roles/" + role + "/permissions", "{\"permissionIds\":[\"" + read + "\"]}").andExpect(status().isOk());
        send(manager, HttpMethod.PUT, access + "/users/" + worker.getId() + "/roles", "{\"roleIds\":[\"" + role + "\"]}").andExpect(status().isOk());

        send(manager, HttpMethod.PUT, access + "/users/" + worker.getId() + "/roles", "{\"roleIds\":[]}").andExpect(status().isOk());
        send(manager, HttpMethod.GET, AUDIT + "/" + latest("UserRoles") + "/undo", null)
                .andExpect(jsonPath("$.fields[0].currentValue").isEmpty()).andExpect(jsonPath("$.fields[0].restoredValue").value("Escritório"));
        undo(latest("UserRoles")).andExpect(status().isOk());
        send(worker, HttpMethod.GET, CUSTOMERS, null).andExpect(status().isOk());

        send(manager, HttpMethod.PUT, access + "/roles/" + role + "/permissions", "{\"permissionIds\":[]}").andExpect(status().isOk());
        send(worker, HttpMethod.GET, CUSTOMERS, null).andExpect(status().isForbidden());
        send(manager, HttpMethod.GET, AUDIT + "/" + latest("RolePermissions") + "/undo", null)
                .andExpect(jsonPath("$.fields[0].permissionCode").value("CUSTOMERS.READ"))
                .andExpect(jsonPath("$.fields[0].restoredValue").value("Permitido"));
        undo(latest("RolePermissions")).andExpect(status().isOk());
        send(worker, HttpMethod.GET, CUSTOMERS, null).andExpect(status().isOk());

        send(manager, HttpMethod.PATCH, access + "/roles/" + role + "/deactivate", null).andExpect(status().is2xxSuccessful());
        send(worker, HttpMethod.GET, CUSTOMERS, null).andExpect(status().isForbidden());
        String deactivation = latest("Role");
        // Quem administra papéis sem ter a permissão do papel não pode devolvê-la.
        User limited = user(company, false);
        grant(limited, company, AccessModule.AUDIT, AccessAction.READ);
        grant(limited, company, AccessModule.ROLES, AccessAction.READ, AccessAction.MANAGE_ROLES);
        send(limited, HttpMethod.POST, AUDIT + "/" + deactivation + "/undo", REASON).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.reason").value("ACCESS_ABOVE_OWN"));
        undo(deactivation).andExpect(status().isOk());
        send(worker, HttpMethod.GET, CUSTOMERS, null).andExpect(status().isOk());
    }

    @Test
    void whoOnlyRequestsNeedsApprovalAndTheRecordMustNotChangeMeanwhile() throws Exception {
        String id = customer("Nome A", "01234567000139");
        User requester = user(company, false);
        grant(requester, company, AccessModule.AUDIT, AccessAction.READ);
        grant(requester, company, AccessModule.CUSTOMERS, AccessAction.READ, AccessAction.REQUEST_UPDATE);
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome B", "01234567000139")).andExpect(status().isOk());
        String event = latest("FinalCustomer");

        send(requester, HttpMethod.GET, AUDIT + "/" + event + "/undo", null).andExpect(jsonPath("$.requiresApproval").value(true));
        String first = requestId(send(requester, HttpMethod.POST, AUDIT + "/" + event + "/undo", REASON).andExpect(status().isAccepted()));
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Nome B"));
        send(manager, HttpMethod.GET, AUDIT + "/" + event + "/undo", null).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        undo(event).andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("UNDO_PENDING_APPROVAL"));

        String decide = "/api/v1/company/change-requests/";
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome B", "11222333000181")).andExpect(status().isOk());
        send(manager, HttpMethod.POST, decide + first + "/approve", "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("UNDO_CHANGED_LATER"));
        send(manager, HttpMethod.POST, decide + first + "/reject", "{\"decisionReason\":\"Mudou\"}").andExpect(status().isOk());

        String second = requestId(send(requester, HttpMethod.POST, AUDIT + "/" + event + "/undo", REASON).andExpect(status().isAccepted()));
        send(manager, HttpMethod.POST, decide + second + "/approve", "{}").andExpect(status().isOk());
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Nome A"))
                .andExpect(jsonPath("$.document").value("11222333000181"));
        send(manager, HttpMethod.GET, AUDIT + "?entityType=FinalCustomer", null)
                .andExpect(jsonPath("$.items[0].undoReason").value("Alterado por engano"))
                .andExpect(jsonPath("$.items[0].origin").value("approval"))
                .andExpect(jsonPath("$.items[?(@.id == '" + event + "')].undoStatus").value("UNDONE"));
    }

    @Test
    void approvalAlsoReopensWorkContactAndSupplier() throws Exception {
        User requester = user(company, false);
        grant(requester, company, AccessModule.AUDIT, AccessAction.READ);
        for (AccessModule module : new AccessModule[]{AccessModule.CUSTOMERS, AccessModule.WORKS, AccessModule.PAYABLES}) {
            grant(requester, company, module, AccessAction.READ, AccessAction.REQUEST_UPDATE);
        }
        String id = customer("Cliente", "01234567000139");
        String contacts = CUSTOMERS + "/" + id + "/contacts";
        send(manager, HttpMethod.POST, contacts, "{\"name\":\"Ana\",\"phone\":\"11999990000\",\"primaryContact\":true}").andExpect(status().isCreated());
        send(manager, HttpMethod.DELETE, contacts + "/" + latestEntity("FinalCustomerContact"), null).andExpect(status().isNoContent());
        requestAndApprove(requester, latest("FinalCustomerContact"));
        send(manager, HttpMethod.GET, contacts, null).andExpect(jsonPath("$[0].name").value("Ana")).andExpect(jsonPath("$[0].primaryContact").value(true));

        String work = "{\"finalCustomerId\":\"" + id + "\",\"name\":\"Obra\",\"executionLocationType\":\"FINAL_CUSTOMER_LOCATION\",\"status\":\"%s\"}";
        send(manager, HttpMethod.POST, "/api/v1/company/works", work.formatted("ACTIVE")).andExpect(status().isCreated());
        String workPath = "/api/v1/company/works/" + latestEntity("Work");
        send(manager, HttpMethod.PUT, workPath, work.formatted("CANCELLED")).andExpect(status().isOk());
        requestAndApprove(requester, latest("Work"));
        send(manager, HttpMethod.GET, workPath, null).andExpect(jsonPath("$.status").value("ACTIVE"));

        send(manager, HttpMethod.POST, "/api/v1/company/suppliers", "{\"name\":\"Areia\"}").andExpect(status().isCreated());
        String supplier = "/api/v1/company/suppliers/" + latestEntity("Supplier");
        send(manager, HttpMethod.DELETE, supplier + "?expectedVersion=0", null).andExpect(status().isNoContent());
        requestAndApprove(requester, latest("Supplier"));
        send(manager, HttpMethod.GET, supplier, null).andExpect(jsonPath("$.active").value(true));
    }

    @Test
    void anotherCompanyAndExpiredCopiesFindNothing() throws Exception {
        String id = customer("Nome A", "01234567000139");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome B", "01234567000139")).andExpect(status().isOk());
        String event = latest("FinalCustomer");
        User foreign = manager(company());
        send(foreign, HttpMethod.GET, AUDIT + "/" + event + "/undo", null).andExpect(status().isNotFound());
        send(foreign, HttpMethod.POST, AUDIT + "/" + event + "/undo", REASON).andExpect(status().isNotFound());

        jdbc.update("update audit_undo_snapshot set created_at = now() - interval '91 days', expires_at = now() - interval '1 day' where audit_event_id = ?::uuid", event);
        send(manager, HttpMethod.GET, AUDIT + "?entityType=FinalCustomer", null).andExpect(jsonPath("$.items[0].undoStatus").isEmpty());
        undo(event).andExpect(status().isNotFound());
        assertThat(undoService.deleteExpired()).isPositive();
        assertThat(jdbc.queryForObject("select count(*) from audit_undo_snapshot where audit_event_id = ?::uuid", Integer.class, event)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_event where id = ?::uuid", Integer.class, event)).isOne();
        send(manager, HttpMethod.GET, CUSTOMERS + "/" + id, null).andExpect(jsonPath("$.name").value("Nome B"));
    }

    private void requestAndApprove(User requester, String event) throws Exception {
        String request = requestId(send(requester, HttpMethod.POST, AUDIT + "/" + event + "/undo", REASON).andExpect(status().isAccepted()));
        send(manager, HttpMethod.POST, "/api/v1/company/change-requests/" + request + "/approve", "{}").andExpect(status().isOk());
    }

    private ResultActions undo(String event) throws Exception {
        return send(manager, HttpMethod.POST, AUDIT + "/" + event + "/undo", REASON);
    }

    private ResultActions send(User user, HttpMethod method, String path, String body) throws Exception {
        var builder = request(method, path).with(jwt().jwt(token -> token.subject(user.getId().toString())));
        return mockMvc.perform(body == null ? builder : builder.contentType("application/json").content(body));
    }

    private String requestId(ResultActions result) throws Exception {
        JsonNode body = mapper.readTree(result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        return body.path("changeRequestId").asString();
    }

    private String latest(String entityType) {
        return latest("id", entityType);
    }

    private String latestEntity(String entityType) {
        return latest("entity_id", entityType);
    }

    private String latest(String column, String entityType) {
        return jdbc.queryForObject("select " + column + "::text from audit_event where company_id = ? and entity_type = ? order by occurred_at desc limit 1",
                String.class, company.getId(), entityType);
    }

    private String customer(String name, String document) throws Exception {
        send(manager, HttpMethod.POST, CUSTOMERS, customerBody(name, document)).andExpect(status().isCreated());
        return latestEntity("FinalCustomer");
    }

    private static String customerBody(String name, String document) {
        return "{\"customerType\":\"LEGAL\",\"name\":\"" + name + "\",\"document\":\"" + document + "\"}";
    }

    private Company company() {
        String suffix = UUID.randomUUID().toString();
        return companies.save(Company.create("Undo " + suffix, "Undo", Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()),
                suffix + "@example.com", null, null, null));
    }

    private User manager(Company target) {
        User user = user(target, true);
        grant(user, target, AccessModule.AUDIT, AccessAction.READ);
        for (AccessModule module : new AccessModule[]{AccessModule.CUSTOMERS, AccessModule.WORKS, AccessModule.PAYABLES, AccessModule.EMPLOYEES}) {
            grant(user, target, module, AccessAction.READ, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT,
                    AccessAction.CANCEL_DIRECT, AccessAction.APPROVE, AccessAction.REJECT);
        }
        grant(user, target, AccessModule.ROLES, AccessAction.READ, AccessAction.MANAGE_ROLES);
        grant(user, target, AccessModule.USERS, AccessAction.READ, AccessAction.MANAGE_USERS);
        return user;
    }

    private User user(Company target, boolean owner) {
        User user = User.create(UUID.randomUUID() + "@example.com", UserType.COMPANY);
        user.activate(passwords.hash("Canteiro#2026Seguro"), Instant.now());
        user = users.save(user);
        companyUsers.save(owner ? CompanyUser.createInitialOwner(user.getId(), target.getId()) : CompanyUser.create(user.getId(), target.getId()));
        return user;
    }

    private void grant(User user, Company target, AccessModule module, AccessAction... actions) {
        Role role = roles.save(Role.create(target.getId(), "Undo test " + UUID.randomUUID(), null));
        for (AccessAction action : actions) {
            permissions.findByModuleAndAction(module, action)
                    .ifPresent(permission -> rolePermissions.save(RolePermission.create(role.getId(), permission.getId())));
        }
        userRoles.save(UserRole.create(user.getId(), role.getId(), target.getId()));
    }
}
