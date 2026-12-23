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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** O aprovador vê como o registro está e como vai ficar antes de decidir. */
@AutoConfigureMockMvc
class ChangeRequestComparisonApiIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String CUSTOMERS = "/api/v1/company/customers";
    private static final String WORKS = "/api/v1/company/works";
    private static final String CONTRACTS = "/api/v1/company/contracts";
    private static final String SUPPLIERS = "/api/v1/company/suppliers";
    private static final AccessModule[] MODULES = {AccessModule.CUSTOMERS, AccessModule.WORKS, AccessModule.CONTRACTS, AccessModule.PAYABLES};

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordHasher passwords;
    @Autowired private CompanyRepository companies;
    @Autowired private UserRepository users;
    @Autowired private CompanyUserRepository companyUsers;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private RolePermissionRepository rolePermissions;
    @Autowired private UserRoleRepository userRoles;

    private Company company;
    private User manager;
    private User requester;

    @BeforeEach
    void setUp() {
        company = company();
        manager = user(true);
        requester = user(false);
        grant(manager, AccessModule.AUDIT, AccessAction.READ);
        grant(requester, AccessModule.AUDIT, AccessAction.READ);
        for (AccessModule module : MODULES) {
            grant(manager, module, AccessAction.READ, AccessAction.CREATE_DIRECT, AccessAction.UPDATE_DIRECT, AccessAction.CANCEL_DIRECT,
                    AccessAction.APPROVE, AccessAction.REJECT);
            grant(requester, module, AccessAction.READ, AccessAction.REQUEST_CREATE, AccessAction.REQUEST_UPDATE, AccessAction.REQUEST_CANCEL);
        }
    }

    @Test
    void comparesACustomerWithTheRecordAsItIsNowAndProtectsTheDocument() throws Exception {
        String id = customer("Construtora Antiga", "01234567000139");
        ask(HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Construtora Nova", "11222333000181"));
        assertThat(pending()).containsExactly("Nome: Construtora Antiga -> Construtora Nova",
                "CPF/CNPJ: Informado -> Outro número informado");
        assertThat(inbox(manager)).doesNotContain("01234567000139", "11222333000181");

        // O nome mudou depois do pedido: a revisão mostra o cadastro de hoje, não o da hora do pedido.
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Construtora Corrigida", "01234567000139")).andExpect(status().isOk());
        assertThat(pending()).contains("Nome: Construtora Corrigida -> Construtora Nova");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Construtora Nova", "11222333000181")).andExpect(status().isOk());
        assertThat(pending()).isEmpty();
        decideAll();

        ask(HttpMethod.PATCH, CUSTOMERS + "/" + id + "/deactivate", "{}");
        assertThat(pending()).containsExactly("Situação: Ativo -> Inativo");
        decideAll();

        ask(HttpMethod.POST, CUSTOMERS, """
                {"customerType":"LEGAL","name":"Cliente Novo","document":"01234567000139",
                 "contacts":[{"name":"Ana","phone":"11999990000","primaryContact":true}],
                 "addresses":[{"street":"Rua Um","number":"10","city":"Santos","state":"SP","country":"BR","primaryAddress":true}]}""");
        assertThat(pending()).containsExactly("Tipo de cliente: null -> Pessoa jurídica", "Nome: null -> Cliente Novo",
                "CPF/CNPJ: null -> Informado", "Contatos: null -> Ana · 11999990000", "Endereços: null -> Rua Um, 10, Santos, SP");
    }

    @Test
    void comparesContactsAndAddressesIncludingShortRequests() throws Exception {
        String customer = CUSTOMERS + "/" + customer("Cliente", "01234567000139");
        send(manager, HttpMethod.POST, customer + "/contacts", "{\"name\":\"Ana\",\"phone\":\"11999990000\",\"primaryContact\":true}").andExpect(status().isCreated());
        String ana = customer + "/contacts/" + latestEntity("FinalCustomerContact");
        send(manager, HttpMethod.POST, customer + "/contacts", "{\"name\":\"Bia\",\"phone\":\"11888880000\",\"primaryContact\":false}").andExpect(status().isCreated());
        String bia = customer + "/contacts/" + latestEntity("FinalCustomerContact");

        ask(HttpMethod.PUT, ana, "{\"name\":\"Ana Souza\",\"phone\":\"11999990000\",\"primaryContact\":true}");
        assertThat(pending()).containsExactly("Nome: Ana -> Ana Souza");
        assertThat(items(manager).get(0).at("/entity/displayName").asString()).isEqualTo("Contato Ana do cliente Cliente");
        decideAll();
        ask(HttpMethod.PUT, bia + "/primary", null);
        assertThat(pending()).containsExactly("Contato principal: Ana -> Bia");
        decideAll();
        ask(HttpMethod.DELETE, ana, null);
        assertThat(pending()).containsExactly("Situação: Ativo -> Inativo", "Contato principal: Ana -> null");
        decideAll();

        String address = "{\"label\":\"Sede\",\"postalCode\":\"%s\",\"street\":\"%s\",\"city\":\"Santos\",\"state\":\"%s\",\"primaryAddress\":true}";
        send(manager, HttpMethod.POST, customer + "/addresses", address.formatted("11010000", "Rua Um", "SP")).andExpect(status().isCreated());
        // CEP com traço é o mesmo CEP: não pode aparecer como mudança.
        ask(HttpMethod.PUT, customer + "/addresses/" + latestEntity("FinalCustomerAddress"), address.formatted("11010-000", " Rua Dois ", "SP"));
        assertThat(pending()).containsExactly("Rua: Rua Um -> Rua Dois");
        assertThat(items(manager).get(0).at("/entity/displayName").asString()).isEqualTo("Endereço Sede do cliente Cliente");
    }

    @Test
    void comparesWorksAndContracts() throws Exception {
        String customerId = customer("Cliente", "01234567000139");
        String work = "{\"finalCustomerId\":\"" + customerId + "\",\"name\":\"%s\",\"reference\":\"OB-1\",\"executionLocationType\":\"FINAL_CUSTOMER_LOCATION\","
                + "\"startedOn\":\"2026-01-10\",\"expectedCompletionOn\":%s,\"status\":\"%s\"}";
        ask(HttpMethod.POST, WORKS, work.formatted("Obra Centro", "null", "ACTIVE"));
        assertThat(pending()).containsExactly("Nome: null -> Obra Centro", "Referência: null -> OB-1", "Cliente: null -> Cliente",
                "Situação: null -> Ativa", "Local de execução: null -> Local do cliente final", "Início: null -> 10/01/2026");
        decideAll();

        send(manager, HttpMethod.POST, WORKS, work.formatted("Obra Centro", "null", "ACTIVE")).andExpect(status().isCreated());
        String workId = latestEntity("Work");
        ask(HttpMethod.PUT, WORKS + "/" + workId, work.formatted("Obra Centro", "\"2026-12-20\"", "SUSPENDED"));
        assertThat(pending()).containsExactly("Situação: Ativa -> Suspensa", "Previsão de conclusão: null -> 20/12/2026");
        decideAll();

        String contract = "{\"workId\":\"" + workId + "\",\"reference\":\"%s\",\"name\":\"%s\",\"status\":\"ACTIVE\",\"startedOn\":\"2026-02-01\"}";
        ask(HttpMethod.POST, CONTRACTS, contract.formatted("CT-1", "Montagem"));
        assertThat(pending()).containsExactly("Nome: null -> Montagem", "Número do contrato: null -> CT-1", "Obra: null -> Obra Centro",
                "Situação: null -> Ativo", "Formação do valor: null -> Preço negociado previamente", "Moeda: null -> Real brasileiro (BRL)",
                "Início: null -> 01/02/2026");
        decideAll();
        send(manager, HttpMethod.POST, CONTRACTS, contract.formatted("CT-1", "Montagem")).andExpect(status().isCreated());
        String contractPath = CONTRACTS + "/" + latestEntity("Contract");
        ask(HttpMethod.PUT, contractPath, contract.formatted("CT-2", "Montagem e solda"));
        assertThat(pending()).containsExactly("Nome: Montagem -> Montagem e solda", "Número do contrato: CT-1 -> CT-2");
        decideAll();
        ask(HttpMethod.PUT, contractPath + "/status", "{\"status\":\"SUSPENDED\"}");
        assertThat(pending()).containsExactly("Situação: Ativo -> Suspenso");
    }

    @Test
    void comparesSuppliersAndUndoRequests() throws Exception {
        ask(HttpMethod.POST, SUPPLIERS, "{\"name\":\"Brita Forte\",\"document\":\"11222333000181\"}");
        assertThat(pending()).containsExactly("Nome: null -> Brita Forte", "CPF/CNPJ: null -> Informado");
        decideAll();
        send(manager, HttpMethod.POST, SUPPLIERS, "{\"name\":\"Areia Boa\",\"document\":\"11222333000181\",\"contactName\":\"Leo\"}").andExpect(status().isCreated());
        String supplier = SUPPLIERS + "/" + latestEntity("Supplier");
        ask(HttpMethod.PUT, supplier, "{\"name\":\"Areia Boa\",\"document\":\"11222333000181\",\"contactName\":\"Bia\",\"contactPhone\":\"11999990000\",\"expectedVersion\":0}");
        assertThat(pending()).containsExactly("Contato: Leo -> Bia", "Telefone: null -> 11999990000");
        decideAll();
        ask(HttpMethod.DELETE, supplier + "?expectedVersion=0", null);
        assertThat(pending()).containsExactly("Situação: Ativo -> Inativo");
        decideAll();
        send(manager, HttpMethod.DELETE, supplier + "?expectedVersion=0", null).andExpect(status().isNoContent());
        askUndo("Supplier");
        assertThat(pending()).containsExactly("Situação: Inativo -> Ativo");
        assertThat(items(manager).get(0).path("justification").asString()).isEqualTo("Alterado por engano");
        decideAll();

        String id = customer("Nome Certo", "01234567000139");
        send(manager, HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome Errado", "01234567000139")).andExpect(status().isOk());
        askUndo("FinalCustomer");
        assertThat(pending()).containsExactly("Nome: Nome Errado -> Nome Certo");
        decideAll();
        String contacts = CUSTOMERS + "/" + id + "/contacts";
        send(manager, HttpMethod.POST, contacts, "{\"name\":\"Ana\",\"phone\":\"11999990000\",\"primaryContact\":true}").andExpect(status().isCreated());
        send(manager, HttpMethod.DELETE, contacts + "/" + latestEntity("FinalCustomerContact"), null).andExpect(status().isNoContent());
        askUndo("FinalCustomerContact");
        assertThat(pending()).containsExactly("Situação: Inativo -> Ativo", "Contato principal: null -> Ana");
    }

    @Test
    void hidesValuesWithoutModuleReadAndKeepsTheInboxWhenAProposalCannotBeCompared() throws Exception {
        String id = customer("Nome A", "01234567000139");
        ask(HttpMethod.PUT, CUSTOMERS + "/" + id, customerBody("Nome B", "01234567000139"));
        User auditor = user(false);
        grant(auditor, AccessModule.AUDIT, AccessAction.READ);
        grant(auditor, AccessModule.CUSTOMERS, AccessAction.APPROVE);
        assertThat(items(auditor)).hasSize(1);
        assertThat(items(auditor).get(0).has("fieldChanges")).isFalse();
        decideAll();

        ask(HttpMethod.POST, WORKS, "{\"finalCustomerId\":\"" + id + "\",\"name\":\"Obra\",\"executionLocationType\":\"FINAL_CUSTOMER_LOCATION\",\"status\":\"ACTIVE\"}");
        User workReader = user(false);
        grant(workReader, AccessModule.AUDIT, AccessAction.READ);
        grant(workReader, AccessModule.WORKS, AccessAction.READ);
        assertThat(inbox(workReader)).contains("Sem permissão para ver o cliente").doesNotContain("Nome A");
        jdbc.update("update change_request set proposed_data = jsonb_set(proposed_data, '{startedOn}', '\"ontem\"') where company_id = ? and status = 'PENDING'", company.getId());
        assertThat(items(manager)).hasSize(1);
        assertThat(items(manager).get(0).has("fieldChanges")).isFalse();
    }

    private void ask(HttpMethod method, String path, String body) throws Exception {
        send(requester, method, path, body).andExpect(status().isAccepted());
    }

    private void askUndo(String entityType) throws Exception {
        String event = jdbc.queryForObject("select id::text from audit_event where company_id = ? and entity_type = ? order by occurred_at desc limit 1",
                String.class, company.getId(), entityType);
        ask(HttpMethod.POST, "/api/v1/company/audit-events/" + event + "/undo", "{\"reason\":\"Alterado por engano\"}");
    }

    private void decideAll() throws Exception {
        for (JsonNode item : items(manager)) {
            send(manager, HttpMethod.POST, "/api/v1/company/change-requests/" + item.path("id").asString() + "/reject",
                    "{\"decisionReason\":\"Teste\"}").andExpect(status().isOk());
        }
    }

    /** Campos da única solicitação pendente, como "Campo: agora -> depois". */
    private List<String> pending() throws Exception {
        List<JsonNode> items = items(manager);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).path("fieldChanges").isArray()).isTrue();
        List<String> lines = new ArrayList<>();
        for (JsonNode field : items.get(0).path("fieldChanges")) {
            lines.add(field.path("label").asString() + ": " + text(field, "currentValue") + " -> " + text(field, "proposedValue"));
        }
        return lines;
    }

    private static String text(JsonNode field, String name) {
        return field.path(name).isNull() || field.path(name).isMissingNode() ? "null" : field.path(name).asString();
    }

    private List<JsonNode> items(User user) throws Exception {
        List<JsonNode> items = new ArrayList<>();
        mapper.readTree(inbox(user)).path("items").forEach(items::add);
        return items;
    }

    private String inbox(User user) throws Exception {
        return send(user, HttpMethod.GET, "/api/v1/company/change-requests", null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private ResultActions send(User user, HttpMethod method, String path, String body) throws Exception {
        var builder = request(method, path).with(jwt().jwt(token -> token.subject(user.getId().toString())));
        return mockMvc.perform(body == null ? builder : builder.contentType("application/json").content(body));
    }

    private String latestEntity(String entityType) {
        return jdbc.queryForObject("select entity_id::text from audit_event where company_id = ? and entity_type = ? order by occurred_at desc limit 1",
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
        return companies.save(Company.create("Comparison " + suffix, "Comparison", Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()),
                suffix + "@example.com", null, null, null));
    }

    private User user(boolean owner) {
        User user = User.create(UUID.randomUUID() + "@example.com", UserType.COMPANY);
        user.activate(passwords.hash("Canteiro#2026Seguro"), Instant.now());
        user = users.save(user);
        companyUsers.save(owner ? CompanyUser.createInitialOwner(user.getId(), company.getId()) : CompanyUser.create(user.getId(), company.getId()));
        return user;
    }

    private void grant(User user, AccessModule module, AccessAction... actions) {
        Role role = roles.save(Role.create(company.getId(), "Comparison test " + UUID.randomUUID(), null));
        for (AccessAction action : actions) {
            permissions.findByModuleAndAction(module, action)
                    .ifPresent(permission -> rolePermissions.save(RolePermission.create(role.getId(), permission.getId())));
        }
        userRoles.save(UserRole.create(user.getId(), role.getId(), company.getId()));
    }
}
