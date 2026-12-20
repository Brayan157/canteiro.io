package com.renovar.canteiro.io.recovery;

import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import com.renovar.canteiro.io.PostgresTestDatabase;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
class PrivateRecoveryIntegrationTest {
    private static final String DUMP = "/tmp/recovery.dump";
    private static final List<String> AREAS = List.of("contracts", "aso", "keys");

    @Test
    void restoresBothPrivateDocumentsAfterLosingTheOriginalServer(@TempDir Path root) throws Exception {
        Path source = root.resolve("source");
        Path backup = root.resolve("backup");
        Path restored = root.resolve("restored");
        for (String area : AREAS) {
            Files.createDirectories(source.resolve(area));
        }
        for (String key : List.of("contract.key", "aso.key")) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            Files.write(source.resolve("keys").resolve(key), Base64.getEncoder().encode(bytes));
        }

        Evidence evidence;
        try (var db = database()) {
            db.start();
            try (var app = ApplicationSession.open(db, source)) {
                evidence = app.seed();
            }
            // No application writers remain during the entire snapshot.
            copyAreas(source, backup);
            var dump = db.execInContainer("pg_dump", "-U", db.getUsername(), "-Fc", "-f", DUMP, db.getDatabaseName());
            assertThat(dump.getExitCode()).as(dump.getStderr()).isZero();
            db.copyFileFromContainer(DUMP, backup.resolve("postgres.dump").toString());
        }
        Files.move(source, root.resolve("offline"));
        copyAreas(backup, restored);
        try (var db = database()) {
            db.start();
            db.copyFileToContainer(MountableFile.forHostPath(backup.resolve("postgres.dump")), DUMP);
            var restore = db.execInContainer("pg_restore", "-U", db.getUsername(), "--single-transaction",
                    "--exit-on-error", "-d", db.getDatabaseName(), DUMP);
            assertThat(restore.getExitCode()).as(restore.getStderr()).isZero();
            try (var app = ApplicationSession.open(db, restored)) {
                app.verify(evidence);
            }
        }
    }

    private PostgreSQLContainer database() {
        return PostgresTestDatabase.create().withDatabaseName("recovery_test")
                .withUsername("recovery_test").withPassword(UUID.randomUUID().toString()).withReuse(false)
                .withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw"))
                .withStartupTimeout(java.time.Duration.ofMinutes(4));
    }

    private void copyAreas(Path from, Path to) throws Exception {
        for (String area : AREAS) {
            try (var paths = Files.walk(from.resolve(area))) {
                var files = paths.filter(Files::isRegularFile).toList();
                assertThat(files).hasSize(area.equals("keys") ? 2 : 1);
                for (Path file : files) {
                    Path target = to.resolve(from.relativize(file));
                    Files.createDirectories(target.getParent());
                    Files.copy(file, target);
                    assertThat(Files.mismatch(file, target)).isEqualTo(-1);
                }
            }
        }
    }

    private record Evidence(UUID owner, UUID foreign, String contract, String aso, byte[] agreement, byte[] proof,
                            List<UUID> auditIds) {}

    @SpringBootTest(properties = {"spring.config.location=classpath:/application-test.properties", "storage.provider=local",
            "integrations.asaas.enabled=false", "integrations.asaas.environment=SANDBOX",
            "subscription.payment-synchronization.enabled=false"})
    @ActiveProfiles({"test", "aso-local"})
    @AutoConfigureMockMvc
    @DirtiesContext
    static class ApplicationSession implements AutoCloseable {
        private static PostgreSQLContainer database;
        private static Path directory;
        private final TestContextManager context = new TestContextManager(ApplicationSession.class);
        @Autowired private JdbcTemplate jdbc;
        @Autowired private MockMvc mvc;
        @Autowired private ObjectMapper json;
        @MockitoBean private AsoAttachmentScanner scanner;

        static ApplicationSession open(PostgreSQLContainer db, Path path) throws Exception {
            database = db;
            directory = path;
            var app = new ApplicationSession();
            app.context.beforeTestClass();
            app.context.prepareTestInstance(app);
            assertThat(app.jdbc.queryForObject("select current_database()", String.class)).isEqualTo(db.getDatabaseName());
            return app;
        }

        @DynamicPropertySource
        static void configure(DynamicPropertyRegistry registry) {
            registry.add("spring.datasource.url", database::getJdbcUrl);
            registry.add("spring.datasource.username", database::getUsername);
            registry.add("spring.datasource.password", database::getPassword);
            registry.add("storage.local.base-path", () -> directory.resolve("contracts").toString());
            registry.add("security.aso.local-storage-directory", () -> directory.resolve("aso").toString());
            registry.add("security.aso.local-key-file", () -> directory.resolve("keys/aso.key").toString());
            registry.add("security.contract-documents.key-file", () -> directory.resolve("keys/contract.key").toString());
        }

        @Override
        public void close() throws Exception {
            context.afterTestClass();
        }

        Evidence seed() throws Exception {
            when(scanner.scan(any())).thenReturn(AsoAttachmentScanner.Verdict.CLEAN);
            var owner = fixture();
            var foreign = fixture();
            for (var actor : List.of(owner, foreign)) {
                grantRolePermissions(actor, "WORKS", "READ");
                grantRolePermissions(actor, "CONTRACTS", "READ", "UPDATE_DIRECT", "VIEW_CONTRACT_DOCUMENT", "MANAGE_CONTRACT_DOCUMENT");
                grantRolePermissions(actor, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH", "VIEW_ASO_ATTACHMENT");
            }
            UUID id = UUID.randomUUID();
            jdbc.update("INSERT INTO contract (id, company_id, work_id, name, status) VALUES (?, ?, ?, 'Synthetic', 'FINALIZED')",
                    id, owner.companyId(), owner.workId());
            String contract = "/api/v1/company/contracts/" + id + "/document";
            var auth = jwt().jwt(token -> token.subject(owner.userId().toString()));
            String base = "/api/v1/company/employees/" + owner.employeeId() + "/aso-records";
            var result = mvc.perform(post(base).with(auth).contentType("application/json")
                    .content("{\"examType\":\"PERIODIC\",\"examinedOn\":\"2025-10-01\"}"))
                    .andExpect(status().isCreated()).andReturn();
            String aso = base + "/" + json.readTree(result.getResponse().getContentAsString()).get("id").asText() + "/attachment";
            byte[] agreement = pdf(1);
            byte[] proof = pdf(2);
            mvc.perform(multipart(contract).file(file(agreement)).with(auth)).andExpect(status().isCreated());
            mvc.perform(multipart(aso).file(file(proof)).with(auth)).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("QUARANTINED"));
            mvc.perform(post(aso + "/verification").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("AVAILABLE"));
            return new Evidence(owner.userId(), foreign.userId(), contract, aso, agreement, proof, auditIds());
        }

        private List<UUID> auditIds() {
            return jdbc.queryForList("select id from audit_event order by id", UUID.class);
        }

        void verify(Evidence evidence) throws Exception {
            assertThat(evidence.auditIds()).isNotEmpty();
            assertThat(auditIds()).containsAll(evidence.auditIds());
            assertThat(jdbc.queryForObject("select sha256 from contract_document", String.class))
                    .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(evidence.agreement())));
            verifyDownload(evidence, evidence.contract(), evidence.agreement(), "contracts");
            verifyDownload(evidence, evidence.aso(), evidence.proof(), "aso");
        }

        private void verifyDownload(Evidence evidence, String path, byte[] original, String area) throws Exception {
            var owner = jwt().jwt(token -> token.subject(evidence.owner().toString()));
            var foreign = jwt().jwt(token -> token.subject(evidence.foreign().toString()));
            mvc.perform(get(path + "/download").with(foreign)).andExpect(status().isNotFound());
            mvc.perform(get(path + "/download").with(owner)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store")).andExpect(content().bytes(original));
            try (var paths = Files.walk(directory.resolve(area))) {
                Path file = paths.filter(Files::isRegularFile).findFirst().orElseThrow();
                byte[] envelope = Files.readAllBytes(file);
                assertThat(envelope).hasSize(original.length + 28);
                byte[] damaged = envelope.clone();
                damaged[damaged.length - 1] ^= 1;
                Files.write(file, damaged);
                mvc.perform(get(path + "/download").with(owner))
                        .andExpect(area.equals("aso") ? status().isConflict() : status().isServiceUnavailable());
                Files.write(file, envelope);
                mvc.perform(get(path + "/download").with(owner)).andExpect(status().isOk())
                        .andExpect(content().bytes(original));
            }
        }

        private MockMultipartFile file(byte[] bytes) {
            return new MockMultipartFile("file", "synthetic.pdf", "application/pdf", bytes);
        }

        private byte[] pdf(int pages) throws Exception {
            try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var bytes = new ByteArrayOutputStream()) {
                for (int index = 0; index < pages; index++) {
                    document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
                }
                document.save(bytes);
                return bytes.toByteArray();
            }
        }

        private Fixture fixture() {
            UUID companyId = UUID.randomUUID();
            String document = companyId.toString().substring(0, 12);
            jdbc.update("INSERT INTO company (id, corporate_name, document, email) VALUES (?, 'Fixture', ?, ?)",
                    companyId, document, companyId + "@example.test");
            return new Fixture(companyId, createWork(companyId), createUser(companyId), createEmployee(companyId));
        }

        private UUID createUser(UUID companyId) {
            UUID userId = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO app_user (id, email, user_type, status, password_hash, password_changed_at)
                    VALUES (?, ?, 'COMPANY', 'ACTIVE', 'synthetic-test-fixture', CURRENT_TIMESTAMP)
                    """,
                    userId, userId + "@example.test");
            jdbc.update("INSERT INTO company_user (id, company_id, user_id) VALUES (?, ?, ?)",
                    UUID.randomUUID(), companyId, userId);
            return userId;
        }

        private UUID createEmployee(UUID companyId) {
            UUID employeeId = UUID.randomUUID();
            jdbc.update("INSERT INTO employee (id, company_id, full_name) VALUES (?, ?, 'Fixture')", employeeId, companyId);
            return employeeId;
        }

        private void grantRolePermissions(Fixture fixture, String module, String... actions) {
            UUID roleId = UUID.randomUUID();
            jdbc.update("INSERT INTO access_role (id, company_id, name) VALUES (?, ?, ?)",
                    roleId, fixture.companyId(), roleId.toString());
            jdbc.update("INSERT INTO user_role (id, user_id, role_id, company_id) VALUES (?, ?, ?, ?)",
                    UUID.randomUUID(), fixture.userId(), roleId, fixture.companyId());
            for (String action : actions) {
                jdbc.update("""
                        INSERT INTO role_permission (id, role_id, permission_id)
                        SELECT ?, ?, id FROM permission WHERE module = ? AND action = ?
                        """, UUID.randomUUID(), roleId, module, action);
            }
        }


        private UUID createWork(UUID companyId) {
            UUID customerId = UUID.randomUUID();
            UUID workId = UUID.randomUUID();
            String document = "%014d".formatted(Math.floorMod(customerId.getLeastSignificantBits(), 100_000_000_000_000L));
            jdbc.update("""
                    INSERT INTO final_customer (id, company_id, customer_type, name, document)
                    VALUES (?, ?, 'LEGAL', 'Fixture', ?)
                    """, customerId, companyId, document);
            jdbc.update("""
                    INSERT INTO obra (id, company_id, final_customer_id, name, status, execution_location_type)
                    VALUES (?, ?, ?, 'Fixture', 'ACTIVE', 'FINAL_CUSTOMER_LOCATION')
                    """, workId, companyId, customerId);
            return workId;
        }

        private record Fixture(UUID companyId, UUID workId, UUID userId, UUID employeeId) {
        }
    }
}
