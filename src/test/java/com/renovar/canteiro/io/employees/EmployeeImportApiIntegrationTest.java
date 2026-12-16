package com.renovar.canteiro.io.employees;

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
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class EmployeeImportApiIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final String BASE = "/api/v1/company/employees/import";
    private static final List<String> HEADER = List.of("Nome completo *", "Cargo *", "Tipo de documento *",
            "Número do documento *", "PIS", "Data de nascimento *", "Tipo de contratação *", "Data de admissão *",
            "Data de desligamento", "Gênero *", "Remuneração *", "Frequência da remuneração *", "Matrícula");

    @Autowired private MockMvc mockMvc;
    @Autowired private CompanyRepository companyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CompanyUserRepository companyUserRepository;
    @Autowired private PasswordHasher passwordHasher;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private RolePermissionRepository rolePermissionRepository;
    @Autowired private UserRoleRepository userRoleRepository;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void templateHasTheColumnsAndRequiresDirectCreation() throws Exception {
        Company company = createCompany("template");
        User manager = createUser(company, "import-template@example.com");
        User reader = createUser(company, "import-template-reader@example.com");
        grant(manager, company, AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        grant(reader, company, AccessModule.EMPLOYEES, AccessAction.READ);

        byte[] template = mockMvc.perform(get(BASE + "/template").with(as(manager)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(template))) {
            assertEquals("Nome completo *", workbook.getSheet("Funcionários").getRow(0).getCell(0).getStringCellValue());
            assertNotNull(workbook.getSheet("Instruções"));
        }
        mockMvc.perform(get(BASE + "/template").with(as(reader))).andExpect(status().isForbidden());
    }

    @Test
    void sameDocumentInAnotherCompanyIsAllowedButRepeatedInsideTheCompanyOrFileIsRejected() throws Exception {
        Company company = createCompany("dup");
        Company competitor = createCompany("dup-other");
        User manager = createUser(company, "import-dup@example.com");
        User competitorManager = createUser(competitor, "import-dup-other@example.com");
        grant(manager, company, AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT, AccessAction.READ);
        grant(competitorManager, competitor, AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT, AccessAction.READ);

        // A outra empresa esqueceu de dar baixa: o mesmo CPF continua cadastrado lá.
        byte[] other = spreadsheet(List.of(row("Ana da Silva", "529.982.247-25", "12345678919", "")));
        String otherHash = hash(preview(competitorManager, other));
        confirm(competitorManager, other, otherHash).andExpect(status().isCreated());

        byte[] file = spreadsheet(List.of(
                row("Ana da Silva", "529.982.247-25", "12345678919", "MAT-1"),
                row("Bruno Souza", "52998224725", null, "MAT-2"),
                row("Carla Lima", "111.444.777-35", null, "MAT-1")));
        var body = new ObjectMapper().readTree(preview(manager, file));
        assertEquals(3, body.path("totalRows").asInt());
        assertEquals(1, body.path("validRows").asInt());
        assertEquals(0, body.path("rows").get(0).path("errors").size());
        assertEquals("CPF terminado em 4725", body.path("rows").get(0).path("document").asText());
        assertEquals("Número do documento", body.path("rows").get(1).path("errors").get(0).path("column").asText());
        assertEquals("Matrícula", body.path("rows").get(2).path("errors").get(0).path("column").asText());
        assertEquals(false, body.toString().contains("3500"));

        confirm(manager, file, body.path("spreadsheetHash").asText()).andExpect(status().isConflict());
        assertEquals(0, employees(company));

        byte[] fixed = spreadsheet(List.of(row("Ana da Silva", "529.982.247-25", "12345678919", "MAT-1")));
        confirm(manager, fixed, hash(preview(manager, fixed))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.created").value(1));
        assertEquals(1, employees(company));
        assertEquals(1, employees(competitor));

        var again = new ObjectMapper().readTree(preview(manager, fixed));
        assertEquals("Já existe um funcionário com este documento nesta empresa.",
                again.path("rows").get(0).path("errors").get(0).path("message").asText());
    }

    @Test
    void confirmationCreatesEveryRowWithEmploymentOnlyWhenTheUserManagesTheTeam() throws Exception {
        Company company = createCompany("employment");
        User manager = createUser(company, "import-employment@example.com");
        User creatorOnly = createUser(company, "import-creator@example.com");
        grant(manager, company, AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        grant(manager, company, AccessModule.WORKFORCE, AccessAction.MANAGE_USERS);
        grant(creatorOnly, company, AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);

        byte[] file = spreadsheet(List.of(row("Ana da Silva", "529.982.247-25", null, ""),
                row("Bruno Souza", "111.444.777-35", null, "")));
        var preview = new ObjectMapper().readTree(preview(manager, file));
        assertEquals(true, preview.path("registersEmployment").asBoolean());
        confirm(manager, file, preview.path("spreadsheetHash").asText()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.created").value(2)).andExpect(jsonPath("$.employmentsRegistered").value(2));
        assertEquals(2, (int) jdbc.queryForObject(
                "SELECT count(*) FROM employee_employment WHERE company_id = ? AND started_on = DATE '2024-03-01' AND ended_on IS NULL",
                Integer.class, company.getId()));
        assertEquals(2, (int) jdbc.queryForObject(
                "SELECT count(*) FROM employee WHERE company_id = ? AND registration_number IS NOT NULL", Integer.class, company.getId()));

        byte[] second = spreadsheet(List.of(row("Carla Lima", "390.533.447-05", null, "")));
        var noEmployment = new ObjectMapper().readTree(preview(creatorOnly, second));
        assertEquals(false, noEmployment.path("registersEmployment").asBoolean());
        confirm(creatorOnly, second, noEmployment.path("spreadsheetHash").asText()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.employmentsRegistered").value(0));
        assertEquals(3, employees(company));
    }

    @Test
    void rejectsAChangedFileAndUsersWhoOnlyRequestApproval() throws Exception {
        Company company = createCompany("hash");
        User manager = createUser(company, "import-hash@example.com");
        User requester = createUser(company, "import-requester@example.com");
        grant(manager, company, AccessModule.EMPLOYEES, AccessAction.CREATE_DIRECT);
        grant(requester, company, AccessModule.EMPLOYEES, AccessAction.REQUEST_CREATE);

        byte[] checked = spreadsheet(List.of(row("Ana da Silva", "529.982.247-25", null, "")));
        byte[] changed = spreadsheet(List.of(row("Ana da Silva", "529.982.247-25", null, ""),
                row("Bruno Souza", "111.444.777-35", null, "")));
        confirm(manager, changed, hash(preview(manager, checked))).andExpect(status().isConflict());
        assertEquals(0, employees(company));

        mockMvc.perform(multipart(BASE + "/preview").file(xlsx(checked)).with(as(requester)))
                .andExpect(status().isForbidden());
        mockMvc.perform(multipart(BASE + "/preview").file(new MockMultipartFile("file", "lista.csv", "text/csv", "a".getBytes()))
                .with(as(manager))).andExpect(status().isBadRequest());
    }

    private String preview(User user, byte[] file) throws Exception {
        return mockMvc.perform(multipart(BASE + "/preview").file(xlsx(file)).with(as(user)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private org.springframework.test.web.servlet.ResultActions confirm(User user, byte[] file, String hash) throws Exception {
        return mockMvc.perform(multipart(BASE + "/confirm").file(xlsx(file)).param("spreadsheetHash", hash).with(as(user)));
    }

    private static String hash(String previewBody) {
        return new ObjectMapper().readTree(previewBody).path("spreadsheetHash").asText();
    }

    private static MockMultipartFile xlsx(byte[] content) {
        return new MockMultipartFile("file", "funcionarios.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", content);
    }

    private static List<Object> row(String name, String cpf, String pis, String registration) {
        return java.util.Arrays.asList(name, "Montador", "CPF", cpf, pis, "20/05/1990", "Empregado(a)", "01/03/2024",
                null, "Feminino", "3.500,00", "Mensal", registration);
    }

    private static byte[] spreadsheet(List<List<Object>> rows) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Funcionários");
            Row header = sheet.createRow(0);
            for (int index = 0; index < HEADER.size(); index++) header.createCell(index).setCellValue(HEADER.get(index));
            for (int line = 0; line < rows.size(); line++) {
                Row row = sheet.createRow(line + 1);
                for (int index = 0; index < rows.get(line).size(); index++) {
                    Object value = rows.get(line).get(index);
                    if (value != null) row.createCell(index).setCellValue(value.toString());
                }
            }
            workbook.write(output);
            return output.toByteArray();
        }
    }

    private int employees(Company company) {
        return jdbc.queryForObject("SELECT count(*) FROM employee WHERE company_id = ?", Integer.class, company.getId());
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor as(User user) {
        return jwt().jwt(token -> token.subject(user.getId().toString()));
    }

    private void grant(User user, Company company, AccessModule module, AccessAction... actions) {
        Role role = roleRepository.save(Role.create(company.getId(), "Import role " + UUID.randomUUID(), null));
        for (AccessAction action : actions) {
            var permission = permissionRepository.findByModuleAndAction(module, action).orElseThrow();
            rolePermissionRepository.save(RolePermission.create(role.getId(), permission.getId()));
        }
        userRoleRepository.save(UserRole.create(user.getId(), role.getId(), company.getId()));
    }

    private Company createCompany(String suffix) {
        return companyRepository.save(Company.create("Construtora " + suffix, null,
                Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()), suffix + "@example.com", null, null, null));
    }

    private User createUser(Company company, String email) {
        User user = User.create(email, UserType.COMPANY);
        user.activate(passwordHasher.hash("Canteiro#2026Seguro"), Instant.now());
        User persisted = userRepository.save(user);
        companyUserRepository.save(CompanyUser.create(persisted.getId(), company.getId()));
        return persisted;
    }
}
