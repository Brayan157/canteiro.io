package com.renovar.canteiro.io.workforce;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner;
import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner.Verdict;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import com.renovar.canteiro.io.workforce.application.WorkforceAdministrationService;
import com.renovar.canteiro.io.workforce.domain.EmployeeEmployment;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockPart;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@ActiveProfiles({"aso-synthetic", "training-certificates", "occupational-exam-attachments"})
class WorkforcePersistenceIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final LocalDate FIRST_DAY = LocalDate.of(2026, 10, 1);
    private static final LocalDate LAST_DAY = LocalDate.of(2026, 10, 10);
    private static final Instant RECORDED_AT = Instant.parse("2026-11-01T12:00:00Z");

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private WorkforceRepository workforce;

    @Autowired
    private WorkforceAdministrationService administration;

    @Autowired
    private TenantContextHolder tenantContext;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @MockitoSpyBean(name = "storageProvider")
    private StorageProvider storage;

    @MockitoSpyBean
    private AsoAttachmentScanner asoScanner;

    @DynamicPropertySource
    static void syntheticAsoProperties(DynamicPropertyRegistry registry) {
        byte[] testKey = new byte[32];
        new SecureRandom().nextBytes(testKey);
        registry.add("security.aso.synthetic-key", () -> Base64.getEncoder().encodeToString(testKey));
        byte[] trainingKey = new byte[32];
        new SecureRandom().nextBytes(trainingKey);
        registry.add("security.training-certificates.synthetic-key", () -> Base64.getEncoder().encodeToString(trainingKey));
        byte[] examKey = new byte[32];
        new SecureRandom().nextBytes(examKey);
        registry.add("security.occupational-exam-attachments.synthetic-key", () -> Base64.getEncoder().encodeToString(examKey));
        registry.add("security.contract-documents.key-file", () -> {
            try {
                var path = Files.createTempFile("contract-pdf-test-", ".key");
                byte[] key = new byte[32];
                new SecureRandom().nextBytes(key);
                Files.writeString(path, Base64.getEncoder().encodeToString(key));
                path.toFile().deleteOnExit();
                return path.toString();
            } catch (java.io.IOException exception) {
                throw new java.io.UncheckedIOException(exception);
            }
        });
    }

    @Test
    void storesPrivateVacationAndNoticePdfsOnTheirExactRevisions() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        var reader = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var foreign = jwt().jwt(token -> token.subject(outsider.userId().toString()));
        var readOnly = jwt().jwt(token -> token.subject(reader.userId().toString()));
        String employments = "/api/v1/company/workforce/employments";
        var created = mvc.perform(post(employments).with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("employeeId", actor.employeeId(), "startedOn", FIRST_DAY))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        UUID employment = UUID.fromString(json.readTree(created.getContentAsString()).get("id").asText());
        byte[] pdf = contractPdf();
        var file = new MockMultipartFile("file", "synthetic.pdf", "application/pdf", pdf);
        UUID period = UUID.randomUUID();
        String vacation = employments + "/" + employment + "/periods/VACATION/" + period + "/revisions/1/document";
        for (String[] sample : List.of(new String[]{"VACATION", "VACATIONS", "ferias.pdf"},
                new String[]{"NOTICE_PERIOD", "NOTICE_PERIODS", "aviso-previo.pdf"})) {
            String kind = sample[0];
            String module = sample[1];
            String path = vacation.replace("/VACATION/", "/" + kind + "/");
            grantRolePermissions(actor, module, "READ", "VIEW_PERIOD_DOCUMENT", "MANAGE_PERIOD_DOCUMENT");
            grantRolePermissions(outsider, module, "READ", "VIEW_PERIOD_DOCUMENT");
            grantRolePermissions(reader, module, "READ", "VIEW_PERIOD_DOCUMENT");
            jdbc.update("""
                    INSERT INTO employee_employment_period_revision (company_id, employee_id, employment_id, kind,
                        period_id, version, operation, started_on, planned_end_on, reason, recorded_by_user_id, recorded_at)
                    VALUES (?, ?, ?, ?, ?, 1, 'CREATE', ?, ?, NULL, ?, CURRENT_TIMESTAMP),
                           (?, ?, ?, ?, ?, 2, 'CANCEL', ?, ?, 'Revisão de QA', ?, CURRENT_TIMESTAMP)
                    """, actor.companyId(), actor.employeeId(), employment, kind, period, FIRST_DAY, LAST_DAY, actor.userId(),
                    actor.companyId(), actor.employeeId(), employment, kind, period, FIRST_DAY, LAST_DAY, actor.userId());
            mvc.perform(get(path).with(auth)).andExpect(status().isNotFound());
            mvc.perform(multipart(path).file(file).with(readOnly)).andExpect(status().isForbidden());
            doReturn(Verdict.INCONCLUSIVE).when(asoScanner).scan(any());
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isServiceUnavailable());
            mvc.perform(get(path).with(auth)).andExpect(status().isNotFound());
            doReturn(Verdict.CLEAN).when(asoScanner).scan(any());
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.filename").value(sample[2]));
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isOk());
            mvc.perform(get(path.replace("/1/document", "/2/document")).with(auth)).andExpect(status().isNotFound());
            mvc.perform(get(path + "/download").with(foreign)).andExpect(status().isNotFound());
            mvc.perform(get(path + "/download").with(readOnly)).andExpect(status().isOk()).andExpect(content().bytes(pdf));
        }
    }

    @Test
    void persistsPrivateContractPdfsOnTheirExactOfficialOrigins() throws Exception {
        var owner = fixture();
        var other = fixture();
        var requester = new Fixture(owner.companyId(), owner.workId(), createUser(owner.companyId()), owner.employeeId());
        grantRolePermissions(owner, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(owner, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS", "MANAGE_EMPLOYMENT_TERMS",
                "VIEW_CONTRACT_DOCUMENT", "MANAGE_CONTRACT_DOCUMENT");
        grantRolePermissions(owner, "WORKS", "READ");
        grantRolePermissions(owner, "CONTRACTS", "READ", "UPDATE_DIRECT", "VIEW_CONTRACT_DOCUMENT", "MANAGE_CONTRACT_DOCUMENT");
        grantRolePermissions(other, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS", "VIEW_CONTRACT_DOCUMENT");
        grantRolePermissions(other, "WORKS", "READ");
        grantRolePermissions(other, "CONTRACTS", "READ", "VIEW_CONTRACT_DOCUMENT");
        grantRolePermissions(requester, "WORKS", "READ");
        grantRolePermissions(requester, "CONTRACTS", "READ", "REQUEST_UPDATE", "VIEW_CONTRACT_DOCUMENT", "MANAGE_CONTRACT_DOCUMENT");
        var auth = jwt().jwt(token -> token.subject(owner.userId().toString()));
        var foreign = jwt().jwt(token -> token.subject(other.userId().toString()));
        var requestOnly = jwt().jwt(token -> token.subject(requester.userId().toString()));
        String employments = "/api/v1/company/workforce/employments";
        var typed = Map.of("employeeId", owner.employeeId(), "startedOn", FIRST_DAY, "operationId", UUID.randomUUID(),
                "contractTerm", Map.of("contractType", "FIXED_TERM", "plannedEndOn", LAST_DAY));
        var response = mvc.perform(post(employments).with(auth).contentType("application/json")
                .content(json.writeValueAsString(typed))).andExpect(status().isCreated()).andReturn().getResponse();
        String employment = json.readTree(response.getContentAsString()).get("id").asText();
        String terms = employments + "/" + employment + "/contract-terms";
        String labor = terms + "/1/document";
        UUID contract = UUID.randomUUID();
        jdbc.update("INSERT INTO contract (id, company_id, work_id, name, status) VALUES (?, ?, ?, 'Synthetic PDF', 'FINALIZED')",
                contract, owner.companyId(), owner.workId());
        String commercial = "/api/v1/company/contracts/" + contract + "/document";
        byte[] pdf = contractPdf();
        var file = new MockMultipartFile("file", "private-name.pdf", "application/pdf", pdf);
        mvc.perform(multipart(commercial).file(file).with(requestOnly)).andExpect(status().isForbidden());
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument();
             var bytes = new ByteArrayOutputStream()) {
            for (int page = 0; page < 101; page++) {
                document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            }
            document.getPages().getCOSObject().setInt(org.apache.pdfbox.cos.COSName.COUNT, 1);
            document.save(bytes);
            byte[] forged = bytes.toByteArray();
            try (var parsed = org.apache.pdfbox.Loader.loadPDF(forged)) {
                assertThat(parsed.getNumberOfPages()).isEqualTo(1);
            }
            mvc.perform(multipart(commercial).file(new MockMultipartFile("file", "miscounted.pdf", "application/pdf", forged))
                    .with(auth)).andExpect(status().isBadRequest());
        }
        for (String path : List.of(labor, commercial)) {
            mvc.perform(get(path).with(auth)).andExpect(status().isNotFound());
            mvc.perform(multipart(path).file(new MockMultipartFile("file", "bad.pdf", "application/pdf", new byte[]{1}))
                    .with(auth)).andExpect(status().isBadRequest());
            doReturn(Verdict.INCONCLUSIVE).when(asoScanner).scan(any());
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isServiceUnavailable());
            mvc.perform(get(path).with(auth)).andExpect(status().isNotFound());
            doReturn(Verdict.CLEAN).when(asoScanner).scan(any());
            org.mockito.Mockito.doThrow(new IllegalStateException("Synthetic storage failure")).doCallRealMethod()
                    .when(storage).store(org.mockito.ArgumentMatchers.contains("/private-contract-documents/"), any());
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.reason").value("CONTRACT_DOCUMENT_STORAGE_UNAVAILABLE"));
            mvc.perform(get(path).with(auth)).andExpect(status().isNotFound());
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isCreated());
            mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isOk());
            mvc.perform(get(path).with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.sizeBytes").value(pdf.length))
                    .andExpect(jsonPath("$.storageKey").doesNotExist());
            mvc.perform(get(path + "/download").with(foreign)).andExpect(status().isNotFound());
            mvc.perform(get(path + "/download").param("inline", "true").with(auth)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline")))
                    .andExpect(content().bytes(pdf));
        }
        mvc.perform(put(terms).with(auth).contentType("application/json")
                        .content("{\"expectedVersion\":1,\"operation\":\"MAKE_INDEFINITE\",\"contractType\":\"INDEFINITE\"}"))
                .andExpect(status().isOk());
        mvc.perform(get(terms + "/2/document").with(auth)).andExpect(status().isNotFound());
        mvc.perform(get(labor + "/download").with(auth)).andExpect(status().isOk()).andExpect(content().bytes(pdf));
    }

    private byte[] contractPdf() throws Exception {
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument();
             var bytes = new ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(bytes);
            return bytes.toByteArray();
        }
    }

    @Test
    void restrictsPrivateExamPdfToConfirmedAdministrativeEvidenceAndItsExactExam() throws Exception {
        var manager = fixture();
        var foreign = fixture();
        var reader = new Fixture(manager.companyId(), manager.workId(), createUser(manager.companyId()), manager.employeeId());
        grantRolePermissions(manager, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH",
                "VIEW_OCCUPATIONAL_EXAM_ATTACHMENT");
        grantRolePermissions(reader, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "VIEW_ASO_ATTACHMENT");
        grantRolePermissions(foreign, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "VIEW_OCCUPATIONAL_EXAM_ATTACHMENT");
        var auth = jwt().jwt(token -> token.subject(manager.userId().toString()));
        var read = jwt().jwt(token -> token.subject(reader.userId().toString()));
        var outside = jwt().jwt(token -> token.subject(foreign.userId().toString()));
        String employee = "/api/v1/company/employees/" + manager.employeeId();
        String exams = employee + "/occupational-exams";
        var record = mvc.perform(post(exams).with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("examName", "Audiometria", "examinedOn", FIRST_DAY))))
                .andExpect(status().isCreated()).andReturn();
        String examId = json.readTree(record.getResponse().getContentAsString()).get("id").asText();
        String path = exams + "/" + examId + "/attachment";
        String asoId = createSyntheticAso(employee + "/aso-records", auth);
        byte[] pdf;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var out = new ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(out);
            pdf = out.toByteArray();
        }
        var file = new MockMultipartFile("file", "nome-privado.pdf", "application/pdf", pdf);
        mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isBadRequest());
        var confirmed = new MockPart("administrativeOnly", "true".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var declined = new MockPart("administrativeOnly", "false".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mvc.perform(multipart(path).file(file).part(declined).with(auth)).andExpect(status().isBadRequest());
        mvc.perform(multipart(exams + "/" + asoId + "/attachment").file(file).part(confirmed).with(auth))
                .andExpect(status().isNotFound());
        var uploaded = mvc.perform(multipart(path).file(file).part(confirmed).with(auth))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("QUARANTINED")).andReturn();
        UUID fileId = UUID.fromString(json.readTree(uploaded.getResponse().getContentAsString()).get("id").asText());
        String key = "companies/" + manager.companyId() + "/occupational-exam-attachments/" + manager.employeeId() + "/"
                + examId + "/" + fileId;
        try {
            assertThat(storage.load(key)).hasSize(pdf.length + 28).isNotEqualTo(pdf);
            mvc.perform(get(path + "/download").with(auth)).andExpect(status().isConflict());
            mvc.perform(get(path).with(read)).andExpect(status().isForbidden());
            mvc.perform(get(path + "/download").with(outside)).andExpect(status().isNotFound());
            mvc.perform(post(path + "/verification").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("QUARANTINED"));
            doReturn(Verdict.CLEAN).when(asoScanner).scan(any());
            mvc.perform(post(path + "/verification").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("AVAILABLE"));
            mvc.perform(put(exams + "/" + examId + "/inactivate").with(auth)).andExpect(status().isNoContent());
            mvc.perform(get(exams).with(auth).param("scope", "HISTORY")).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].attachment").doesNotExist());
            mvc.perform(get(path + "/download").with(auth)).andExpect(status().isOk())
                    .andExpect(content().bytes(pdf)).andExpect(header().string("Cache-Control", "no-store"));
            assertThat(jdbc.queryForList("""
                    SELECT concat(action, '|', metadata->>'category') FROM audit_event
                    WHERE entity_type = 'OccupationalExamAttachment' AND entity_id = ?
                    """, String.class, fileId)).containsExactlyInAnyOrder("CREATE|EXAM", "UPDATE|EXAM", "VIEW_SENSITIVE|EXAM");
        } finally {
            storage.delete(key);
        }
    }

    @Test
    void quarantinesThePrivateCertificateAndKeepsItOnTheOriginalCourseAfterRenewal() throws Exception {
        var manager = fixture();
        var foreign = fixture();
        var reader = new Fixture(manager.companyId(), manager.workId(), createUser(manager.companyId()), manager.employeeId());
        grantRolePermissions(manager, "EMPLOYEES", "VIEW_TRAINING_RECORDS", "MANAGE_TRAINING_RECORDS", "VIEW_TRAINING_CERTIFICATE");
        grantRolePermissions(reader, "EMPLOYEES", "VIEW_TRAINING_RECORDS");
        grantRolePermissions(foreign, "EMPLOYEES", "VIEW_TRAINING_RECORDS", "VIEW_TRAINING_CERTIFICATE");
        var manage = jwt().jwt(token -> token.subject(manager.userId().toString()));
        var read = jwt().jwt(token -> token.subject(reader.userId().toString()));
        var outside = jwt().jwt(token -> token.subject(foreign.userId().toString()));
        String training = "/api/v1/company/employees/" + manager.employeeId() + "/training-records";
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String expired = json.writeValueAsString(Map.of("title", "NR 35", "issuedOn", today.minusDays(60),
                "validUntil", today.minusDays(1)));
        var record = mvc.perform(post(training).with(manage).contentType("application/json").content(expired))
                .andExpect(status().isCreated()).andReturn();
        String recordId = json.readTree(record.getResponse().getContentAsString()).get("id").asText();
        String certificate = training + "/" + recordId + "/certificate";
        byte[] pdf;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var output = new ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(output);
            pdf = output.toByteArray();
        }
        var file = new MockMultipartFile("file", "certificado.pdf", "application/pdf", pdf);
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", png);
        mvc.perform(multipart(certificate).file(new MockMultipartFile("file", "falso.pdf", "application/pdf", png.toByteArray()))
                .with(manage)).andExpect(status().isBadRequest());
        var created = mvc.perform(multipart(certificate).file(file).with(manage)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("QUARANTINED"))
                .andExpect(jsonPath("$.storageKey").doesNotExist()).andReturn();
        String attachmentId = json.readTree(created.getResponse().getContentAsString()).get("id").asText();
        String key = "companies/" + manager.companyId() + "/training-certificates/" + manager.employeeId() + "/"
                + recordId + "/" + attachmentId;
        try {
            assertThat(storage.load(key)).hasSize(pdf.length + 28).isNotEqualTo(pdf);
            mvc.perform(multipart(certificate).file(file).with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(attachmentId));
            mvc.perform(get(certificate + "/download").with(manage)).andExpect(status().isConflict());
            mvc.perform(post(certificate + "/verification").with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("QUARANTINED"));
            doReturn(Verdict.CLEAN).when(asoScanner).scan(any());
            mvc.perform(post(certificate + "/verification").with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("AVAILABLE"));
            mvc.perform(get(certificate).with(read)).andExpect(status().isForbidden());
            mvc.perform(get(certificate + "/download").with(outside)).andExpect(status().isNotFound());
            String renewal = json.writeValueAsString(Map.of("title", "NR 35", "issuedOn", today));
            var renewed = mvc.perform(post(training + "/" + recordId + "/renew").with(manage)
                            .contentType("application/json").content(renewal))
                    .andExpect(status().isCreated()).andReturn();
            String renewedId = json.readTree(renewed.getResponse().getContentAsString()).get("id").asText();
            String renewedVersion = json.readTree(renewed.getResponse().getContentAsString()).get("version").asText();
            String invalidCorrection = json.writeValueAsString(Map.of("title", "NR 35", "issuedOn", today.minusDays(60),
                    "expectedVersion", renewedVersion));
            mvc.perform(put(training + "/" + renewedId).with(manage).contentType("application/json")
                            .content(invalidCorrection)).andExpect(status().isConflict());
            String historyVersion = json.readTree(mvc.perform(get(training).with(manage).param("scope", "HISTORY"))
                    .andReturn().getResponse().getContentAsString()).get(0).get("version").asText();
            String correction = json.writeValueAsString(Map.of("title", "NR 35 corrigida", "issuedOn", today.minusDays(60),
                    "validUntil", today.minusDays(1), "expectedVersion", historyVersion));
            mvc.perform(put(training + "/" + recordId).with(read).contentType("application/json")
                            .content(correction)).andExpect(status().isForbidden());
            mvc.perform(put(training + "/" + recordId).with(manage).contentType("application/json").content(correction))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(recordId))
                    .andExpect(jsonPath("$.inactiveAt").isNotEmpty()).andExpect(jsonPath("$.title").value("NR 35 corrigida"));
            mvc.perform(put(training + "/" + recordId).with(manage).contentType("application/json").content(correction))
                    .andExpect(status().isConflict());
            mvc.perform(get(training + "/" + renewedId + "/certificate").with(manage)).andExpect(status().isNotFound());
            mvc.perform(get(training).with(read).param("scope", "HISTORY")).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].id").value(recordId)).andExpect(jsonPath("$[0].certificate").doesNotExist());
            mvc.perform(get(certificate + "/download").with(manage)).andExpect(status().isOk())
                    .andExpect(content().bytes(pdf)).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"certificado.pdf\""));
        } finally {
            storage.delete(key);
        }
    }

    @Test
    void quarantinesEncryptedAsoAndRechecksPermissionBeforeEveryDownload() throws Exception {
        var manager = fixture();
        var reader = new Fixture(manager.companyId(), manager.workId(), createUser(manager.companyId()), manager.employeeId());
        var foreign = fixture();
        grantRolePermissions(manager, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH");
        grantRolePermissions(reader, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "VIEW_ASO_ATTACHMENT");
        grantRolePermissions(foreign, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "VIEW_ASO_ATTACHMENT");
        var manage = jwt().jwt(token -> token.subject(manager.userId().toString()));
        var view = jwt().jwt(token -> token.subject(reader.userId().toString()));
        var outside = jwt().jwt(token -> token.subject(foreign.userId().toString()));
        String base = "/api/v1/company/employees/" + manager.employeeId() + "/aso-records";
        String recordId = createSyntheticAso(base, manage);
        String path = base + "/" + recordId + "/attachment";
        byte[] syntheticPdf;
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument(); var output = new ByteArrayOutputStream()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.save(output);
            syntheticPdf = output.toByteArray();
        }
        var file = new MockMultipartFile("file", "original-name.txt", "text/plain", syntheticPdf);
        mvc.perform(multipart(path).file(file).with(view)).andExpect(status().isForbidden());
        mvc.perform(multipart(path).file(new MockMultipartFile("file", "wrong.pdf", "application/pdf", new byte[] {1}))
                .with(manage)).andExpect(status().isBadRequest());
        var created = mvc.perform(multipart(path).file(file).with(manage)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("QUARANTINED"))
                .andExpect(jsonPath("$.contentType").value("application/pdf"))
                .andExpect(jsonPath("$.storageKey").doesNotExist()).andReturn();
        String id = json.readTree(created.getResponse().getContentAsString()).get("id").asText();
        String key = "companies/" + manager.companyId() + "/occupational-health/" + manager.employeeId() + "/" + recordId + "/" + id;
        try {
            byte[] encrypted = storage.load(key);
            assertThat(encrypted).hasSize(syntheticPdf.length + 28);
            assertThat(new String(encrypted, 0, 4, java.nio.charset.StandardCharsets.US_ASCII)).isNotEqualTo("%PDF");
            mvc.perform(multipart(path).file(file).with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(id));
            mvc.perform(get(path).with(manage)).andExpect(status().isForbidden());
            mvc.perform(get(path).with(outside)).andExpect(status().isNotFound());
            mvc.perform(get(path + "/download").with(view)).andExpect(status().isConflict());
            mvc.perform(post(path + "/verification").with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("QUARANTINED"));
            doReturn(Verdict.INCONCLUSIVE).when(asoScanner).scan(any());
            mvc.perform(post(path + "/verification").with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("QUARANTINED"));
            doReturn(Verdict.CLEAN).when(asoScanner).scan(any());
            mvc.perform(post(path + "/verification").with(manage)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("AVAILABLE"));
            mvc.perform(get(path + "/download").with(view)).andExpect(status().isOk())
                    .andExpect(content().bytes(syntheticPdf)).andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(header().string("Content-Disposition", "attachment; filename=\"aso.pdf\""))
                    .andExpect(header().string("X-Content-Type-Options", "nosniff"));
            jdbc.update("DELETE FROM user_role WHERE user_id = ?", reader.userId());
            grantRolePermissions(reader, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH");
            mvc.perform(get(path + "/download").with(view)).andExpect(status().isForbidden());
            assertThat(jdbc.queryForList("""
                    SELECT action FROM audit_event WHERE entity_type = 'AsoAttachment' AND entity_id = ?
                    """, String.class, UUID.fromString(id))).containsExactlyInAnyOrder("CREATE", "UPDATE", "VIEW_SENSITIVE");
        } finally {
            storage.delete(key);
        }
    }

    @Test
    void rejectsSyntheticPhotoOnDetectionAndExportsTheProfileContract() throws Exception {
        var manager = fixture();
        grantRolePermissions(manager, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH", "VIEW_ASO_ATTACHMENT");
        var auth = jwt().jwt(token -> token.subject(manager.userId().toString()));
        String base = "/api/v1/company/employees/" + manager.employeeId() + "/aso-records";
        String recordId = createSyntheticAso(base, auth);
        String path = base + "/" + recordId + "/attachment";
        var image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", image);
        int originalSize = image.size();
        image.write("synthetic trailing data".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var file = new MockMultipartFile("file", "synthetic.png", "image/png", image.toByteArray());
        var result = mvc.perform(multipart(path).file(file).with(auth)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.sizeBytes").value(originalSize)).andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).get("id").asText();
        String key = "companies/" + manager.companyId() + "/occupational-health/" + manager.employeeId() + "/" + recordId + "/" + id;
        try {
            doReturn(Verdict.DETECTED).when(asoScanner).scan(any());
            mvc.perform(post(path + "/verification").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("REJECTED"));
            mvc.perform(get(path + "/download").with(auth)).andExpect(status().isConflict());
            doReturn(Verdict.CLEAN).when(asoScanner).scan(any());
            mvc.perform(post(path + "/verification").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("REJECTED"));
        } finally {
            storage.delete(key);
        }
        String openApi = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String contractPath = "/api/v1/company/employees/{employeeId}/aso-records/{recordId}/attachment";
        var paths = json.readTree(openApi).path("paths");
        assertThat(paths.path(contractPath).path("post").path("requestBody").path("content").has("multipart/form-data")).isTrue();
        assertThat(paths.path(contractPath + "/verification").has("post")).isTrue();
        assertThat(paths.path(contractPath + "/download").path("get").path("responses").path("200")
                .path("content").has("application/pdf")).isTrue();
        String exportPath = System.getenv("ASO_OPENAPI_EXPORT_PATH");
        if (exportPath != null && !exportPath.isBlank()) {
            Files.writeString(Path.of(exportPath), openApi);
        }
    }

    private String createSyntheticAso(String base, org.springframework.test.web.servlet.request.RequestPostProcessor auth)
            throws Exception {
        var result = mvc.perform(post(base).with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("examType", "PERIODIC", "examinedOn", FIRST_DAY))))
                .andExpect(status().isCreated()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    void renewsOnlyTheSelectedTrainingAndReplaysConcurrentRequests() throws Exception {
        var actor = fixture();
        var other = fixture();
        grantRolePermissions(actor, "EMPLOYEES", "VIEW_TRAINING_RECORDS", "MANAGE_TRAINING_RECORDS");
        grantRolePermissions(other, "EMPLOYEES", "VIEW_TRAINING_RECORDS", "MANAGE_TRAINING_RECORDS");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var outsider = jwt().jwt(token -> token.subject(other.userId().toString()));
        String path = "/api/v1/company/employees/" + actor.employeeId() + "/training-records";
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String oldInput = json.writeValueAsString(Map.of("title", "Curso", "issuedOn", today.minusDays(60),
                "validUntil", today.minusDays(1)));
        var predecessor = mvc.perform(post(path).with(auth).contentType("application/json").content(oldInput))
                .andExpect(status().isCreated()).andReturn();
        String id = json.readTree(predecessor.getResponse().getContentAsString()).get("id").asText();
        var unrelated = mvc.perform(post(path).with(auth).contentType("application/json").content(oldInput))
                .andExpect(status().isCreated()).andReturn();
        String unrelatedId = json.readTree(unrelated.getResponse().getContentAsString()).get("id").asText();
        String input = json.writeValueAsString(Map.of("title", "Curso atualizado", "issuedOn", today,
                "validUntil", today.plusDays(60)));
        String renew = path + "/" + id + "/renew";
        mvc.perform(post(renew).with(outsider).contentType("application/json").content(input))
                .andExpect(status().isNotFound());
        var barrier = new CyclicBarrier(2);
        java.util.concurrent.Callable<org.springframework.mock.web.MockHttpServletResponse> call = () -> {
            barrier.await(5, TimeUnit.SECONDS);
            return mvc.perform(post(renew).with(auth).contentType("application/json").content(input)).andReturn().getResponse();
        };
        try (var executor = Executors.newFixedThreadPool(2)) {
            var outcomes = executor.invokeAll(List.of(call, call), 20, TimeUnit.SECONDS);
            var first = outcomes.get(0).get();
            var second = outcomes.get(1).get();
            assertThat(List.of(first.getStatus(), second.getStatus())).containsExactlyInAnyOrder(201, 200);
            assertThat(json.readTree(first.getContentAsString()).get("id").asText())
                    .isEqualTo(json.readTree(second.getContentAsString()).get("id").asText());
        }
        mvc.perform(post(renew).with(auth).contentType("application/json")
                        .content(input.replace("Curso atualizado", "Outro curso")))
                .andExpect(status().isConflict());
        mvc.perform(get(path).with(auth).param("scope", "CURRENT")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].renewsRecordId").value(id))
                .andExpect(jsonPath("$[1].id").value(unrelatedId));
        mvc.perform(get(path).with(auth).param("scope", "HISTORY").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].inactiveAt").isNotEmpty());
        mvc.perform(get(path).with(auth).param("scope", "HISTORY").param("offset", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(path).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void recordsMultipleNamedOccupationalExamsIndependentlyOfAsoAndProtectsTheirHistory() throws Exception {
        var secretary = fixture();
        var foreign = fixture();
        var reader = new Fixture(secretary.companyId(), secretary.workId(), createUser(secretary.companyId()),
                secretary.employeeId());
        grantRolePermissions(secretary, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH");
        grantRolePermissions(foreign, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH");
        grantRolePermissions(reader, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH");
        var edit = jwt().jwt(token -> token.subject(secretary.userId().toString()));
        var read = jwt().jwt(token -> token.subject(reader.userId().toString()));
        var outside = jwt().jwt(token -> token.subject(foreign.userId().toString()));
        String employee = "/api/v1/company/employees/" + secretary.employeeId();
        String exams = employee + "/occupational-exams";
        String aso = employee + "/aso-records";
        String asoId = createSyntheticAso(aso, edit);
        String audiometry = json.writeValueAsString(Map.of("examName", "  Audiometria  ", "examinedOn", FIRST_DAY,
                "validUntil", LAST_DAY));
        var result = mvc.perform(post(exams).with(edit).contentType("application/json").content(audiometry))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.examName").value("Audiometria"))
                .andExpect(jsonPath("$.examType").doesNotExist()).andReturn();
        String examId = json.readTree(result.getResponse().getContentAsString()).get("id").asText();
        String blood = json.writeValueAsString(Map.of("examName", "Exame de sangue", "examinedOn", LAST_DAY));
        mvc.perform(post(exams).with(edit).contentType("application/json").content(blood))
                .andExpect(status().isCreated());
        mvc.perform(post(exams).with(read).contentType("application/json").content(blood))
                .andExpect(status().isForbidden());
        mvc.perform(post(exams).with(edit).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("examName", "  ", "examinedOn", FIRST_DAY))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(exams).with(outside)).andExpect(status().isNotFound());
        mvc.perform(get(exams).with(read).param("limit", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].examName").value("Exame de sangue"));
        mvc.perform(put(aso + "/" + examId + "/inactivate").with(edit)).andExpect(status().isNotFound());
        mvc.perform(put(exams + "/" + asoId + "/inactivate").with(edit)).andExpect(status().isNotFound());
        mvc.perform(put(exams + "/" + examId + "/inactivate").with(outside)).andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(put(exams + "/" + examId + "/inactivate").with(edit)).andExpect(status().isNoContent());
        }
        mvc.perform(get(exams).with(read).param("scope", "HISTORY")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(examId))
                .andExpect(jsonPath("$[0].inactiveAt").isNotEmpty());
        mvc.perform(get(exams).with(read).param("scope", "CURRENT")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(aso).with(read)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(asoId)).andExpect(jsonPath("$[0].examType").value("PERIODIC"));
    }

    @Test
    void separatesAdministrativeAsoAndTrainingHistoryByPermissionAndCompany() throws Exception {
        var hr = fixture();
        var sst = new Fixture(hr.companyId(), hr.workId(), createUser(hr.companyId()), hr.employeeId());
        var other = fixture();
        grantRolePermissions(hr, "EMPLOYEES", "VIEW_TRAINING_RECORDS", "MANAGE_TRAINING_RECORDS");
        grantRolePermissions(sst, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH", "MANAGE_OCCUPATIONAL_HEALTH");
        grantRolePermissions(other, "EMPLOYEES", "VIEW_OCCUPATIONAL_HEALTH");
        var hrAuth = jwt().jwt(token -> token.subject(hr.userId().toString()));
        var sstAuth = jwt().jwt(token -> token.subject(sst.userId().toString()));
        var otherAuth = jwt().jwt(token -> token.subject(other.userId().toString()));
        String base = "/api/v1/company/employees/" + hr.employeeId();
        String training = base + "/training-records";
        String aso = base + "/aso-records";
        for (String title : List.of("Curso inicial", "Reciclagem")) {
            mvc.perform(post(training).with(hrAuth).contentType("application/json")
                            .content(json.writeValueAsString(Map.of("title", title, "issuedOn", FIRST_DAY))))
                    .andExpect(status().isCreated());
        }
        mvc.perform(get(training).with(hrAuth).param("offset", "1").param("limit", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(training).with(sstAuth)).andExpect(status().isForbidden());
        mvc.perform(get(aso).with(hrAuth)).andExpect(status().isForbidden());
        mvc.perform(get(aso).with(otherAuth)).andExpect(status().isNotFound());
        var input = Map.of("examType", "PERIODIC", "examinedOn", FIRST_DAY, "validUntil", LAST_DAY);
        var first = mvc.perform(post(aso).with(sstAuth).contentType("application/json")
                        .content(json.writeValueAsString(input)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.diagnosis").doesNotExist())
                .andExpect(jsonPath("$.examName").doesNotExist()).andReturn();
        String id = json.readTree(first.getResponse().getContentAsString()).get("id").asText();
        var named = mvc.perform(post(aso).with(sstAuth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("examType", "RETURN_TO_WORK", "examinedOn", LAST_DAY,
                                "examName", "  Audiometria  "))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.examName").value("Audiometria"))
                .andExpect(jsonPath("$.examType").value("RETURN_TO_WORK")).andReturn();
        UUID namedId = UUID.fromString(json.readTree(named.getResponse().getContentAsString()).get("id").asText());
        String asoVersion = json.readTree(named.getResponse().getContentAsString()).get("version").asText();
        String correction = json.writeValueAsString(Map.of("examType", "PERIODIC", "examinedOn", LAST_DAY,
                "examName", "Nome corrigido", "expectedVersion", asoVersion));
        mvc.perform(put(aso + "/" + namedId).with(hrAuth).contentType("application/json").content(correction))
                .andExpect(status().isForbidden());
        mvc.perform(put(aso + "/" + namedId).with(sstAuth).contentType("application/json").content(correction))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(namedId.toString()))
                .andExpect(jsonPath("$.examName").value("Nome corrigido"));
        mvc.perform(put(aso + "/" + namedId).with(sstAuth).contentType("application/json").content(correction))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("""
                SELECT concat(before_data, after_data, metadata) FROM audit_event
                WHERE entity_id = ? AND entity_type = 'EmployeeComplianceRecord' AND action = 'UPDATE'
                """, String.class, namedId)).doesNotContain("Audiometria", "Nome corrigido");
        assertThat(jdbc.queryForObject("""
                SELECT concat(before_data, after_data, metadata) FROM audit_event
                WHERE entity_id = ? AND entity_type = 'EmployeeComplianceRecord' AND action = 'CREATE'
                """, String.class, namedId)).doesNotContain("Audiometria");
        mvc.perform(post(aso).with(sstAuth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("examType", "PERIODIC", "examinedOn", LAST_DAY,
                                "examName", "a".repeat(121)))))
                .andExpect(status().isBadRequest());
        mvc.perform(post(aso).with(sstAuth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("examType", "PERIODIC", "examinedOn", LAST_DAY,
                                "validUntil", FIRST_DAY))))
                .andExpect(status().isBadRequest());
        mvc.perform(put(training + "/" + id + "/inactivate").with(hrAuth)).andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(put(aso + "/" + id + "/inactivate").with(sstAuth)).andExpect(status().isNoContent());
        }
        mvc.perform(get(aso).with(sstAuth)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].examName").value("Nome corrigido"))
                .andExpect(jsonPath("$[1].examName").doesNotExist())
                .andExpect(jsonPath("$[1].inactiveAt").isNotEmpty());
    }

    @Test
    void versionsContractTermsWithoutEndingEmploymentOrGrantingHrAccessToStaffing() throws Exception {
        var actor = fixture();
        var other = fixture();
        var staffing = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        var reader = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(staffing, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS", "MANAGE_EMPLOYMENT_TERMS");
        grantRolePermissions(other, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS");
        grantRolePermissions(reader, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var staffingAuth = jwt().jwt(token -> token.subject(staffing.userId().toString()));
        var otherAuth = jwt().jwt(token -> token.subject(other.userId().toString()));
        var readerAuth = jwt().jwt(token -> token.subject(reader.userId().toString()));
        String base = "/api/v1/company/workforce/employments";
        var created = mvc.perform(post(base).with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("employeeId", actor.employeeId(), "startedOn", FIRST_DAY))))
                .andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(json.readTree(created.getResponse().getContentAsString()).get("id").asText());
        String path = base + "/" + id + "/contract-terms";
        mvc.perform(get(base).with(readerAuth).param("employeeId", actor.employeeId().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id.toString()));
        mvc.perform(get(path).with(auth)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.revisions").isEmpty());
        mvc.perform(get(path).with(staffingAuth)).andExpect(status().isForbidden());
        mvc.perform(get(path).with(otherAuth)).andExpect(status().isNotFound());
        String initial = json.writeValueAsString(Map.of("expectedVersion", 0, "operation", "RECORD",
                "contractType", "PROBATION", "plannedEndOn", LAST_DAY.plusDays(18)));
        mvc.perform(put(path).with(staffingAuth).contentType("application/json").content(initial))
                .andExpect(status().isForbidden());
        assertTermCommand(path, auth, 0, "RECORD", "PROBATION", FIRST_DAY.plusDays(90), 400);
        assertTermCommand(path, auth, 0, "RECORD", "FIXED_TERM", FIRST_DAY.plusYears(2), 400);
        mvc.perform(put(path).with(auth).contentType("application/json")
                        .content("{\"expectedVersion\":0,\"operation\":\"RECORD\",\"contractType\":\"PROBATION\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path).with(auth).contentType("application/json").content(initial))
                .andExpect(status().isOk()).andExpect(jsonPath("$.employmentVersion").value(1));
        mvc.perform(put(path).with(auth).contentType("application/json").content(initial))
                .andExpect(status().isConflict());
        var extension = Map.of("expectedVersion", 1, "operation", "EXTEND", "contractType", "PROBATION",
                "plannedEndOn", FIRST_DAY.plusDays(80));
        mvc.perform(put(path).with(auth).contentType("application/json").content(json.writeValueAsString(extension)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.employmentVersion").value(2));
        assertTermCommand(path, auth, 2, "EXTEND", "PROBATION", FIRST_DAY.plusDays(89), 409);
        mvc.perform(put(path).with(auth).contentType("application/json")
                        .content("{\"expectedVersion\":2,\"operation\":\"MAKE_INDEFINITE\",\"contractType\":\"INDEFINITE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.employmentVersion").value(3));
        mvc.perform(get(path).with(auth).param("limit", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.employmentId").value(id.toString())).andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.revisions[0].contractType").value("INDEFINITE"))
                .andExpect(jsonPath("$.revisions[1].operation").value("EXTEND"));
        mvc.perform(get(path).with(auth).param("offset", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.revisions[0].operation").value("RECORD"));
        assertThat(workforce.findEmployment(actor.companyId(), id).orElseThrow().endedOn()).isNull();
        mvc.perform(get(base).with(staffingAuth).param("employeeId", actor.employeeId().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].contractType").doesNotExist());
    }

    @Test
    void createsEmploymentAndInitialTermAtomically() throws Exception {
        var actor = fixture();
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "EMPLOYEES", "VIEW_EMPLOYMENT_TERMS", "MANAGE_EMPLOYMENT_TERMS");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        String base = "/api/v1/company/workforce/employments";
        var payload = new java.util.HashMap<String, Object>(Map.of("employeeId", actor.employeeId(),
                "startedOn", FIRST_DAY, "contractTerm", Map.of("contractType", "FIXED_TERM"),
                "operationId", UUID.randomUUID()));
        mvc.perform(post(base).with(auth).contentType("application/json").content(json.writeValueAsString(payload)))
                .andExpect(status().isBadRequest());
        assertThat(workforce.listEmployments(actor.companyId(), actor.employeeId(), 0, 20)).isEmpty();
        payload.put("contractTerm", Map.of("contractType", "FIXED_TERM", "plannedEndOn", LAST_DAY));
        String body = json.writeValueAsString(payload);
        var created = mvc.perform(post(base).with(auth).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.version").value(1)).andReturn();
        var id = json.readTree(created.getResponse().getContentAsString()).get("id").asText();
        mvc.perform(post(base).with(auth).contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(get(base + "/" + id + "/contract-terms").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revisions[0].contractType").value("FIXED_TERM"));
        String dates = "/api/v1/company/workforce/employment-dates";
        mvc.perform(get(dates).with(auth).param("kind", "CONTRACT_TERM"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].employmentId").value(id));
        var conversion = Map.of("expectedVersion", 1, "operation", "MAKE_INDEFINITE",
                "contractType", "INDEFINITE", "operationId", UUID.randomUUID());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(put(base + "/" + id + "/contract-terms").with(auth).contentType("application/json")
                    .content(json.writeValueAsString(conversion)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.employmentVersion").value(2));
        }
        mvc.perform(get(base + "/" + id + "/contract-terms").with(auth).param("offset", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.current.contractType").value("INDEFINITE"))
                .andExpect(jsonPath("$.status").value("NO_PLANNED_END"))
                .andExpect(jsonPath("$.revisions[0].contractType").value("FIXED_TERM"));
        mvc.perform(get(dates).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void restrictsAndProjectsOfficialEmploymentDates() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        var staffing = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "VACATIONS", "READ", "CREATE_DIRECT", "UPDATE_DIRECT", "CANCEL_DIRECT");
        grantRolePermissions(actor, "NOTICE_PERIODS", "READ", "CREATE_DIRECT", "CANCEL_DIRECT");
        grantRolePermissions(outsider, "VACATIONS", "READ");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var other = jwt().jwt(token -> token.subject(outsider.userId().toString()));
        var restricted = jwt().jwt(token -> token.subject(staffing.userId().toString()));
        String base = "/api/v1/company/workforce";
        mvc.perform(get(base + "/employment-dates").with(restricted)).andExpect(status().isForbidden());
        var creation = mvc.perform(post(base + "/employments").with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("employeeId", actor.employeeId(), "startedOn", FIRST_DAY))))
                .andExpect(status().isCreated()).andReturn();
        String id = json.readTree(creation.getResponse().getContentAsString()).get("id").asText();
        String periods = base + "/employments/" + id + "/periods/VACATION";
        mvc.perform(get(periods).with(other)).andExpect(status().isNotFound());
        var overview = mvc.perform(get(base + "/employment-dates").with(auth)).andExpect(status().isOk()).andReturn();
        LocalDate today = LocalDate.parse(json.readTree(overview.getResponse().getContentAsString()).get("asOf").asText());
        String path = periods + "/" + UUID.randomUUID();
        String body = json.writeValueAsString(Map.of("operation", "CREATE", "expectedVersion", 0,
                "startedOn", today, "plannedEndOn", today));
        mvc.perform(put(path).with(auth).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.period.status").value("IN_PROGRESS"));
        mvc.perform(put(path).with(auth).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.period.version").value(1));
        mvc.perform(put(periods + "/" + UUID.randomUUID()).with(auth).contentType("application/json").content(body))
                .andExpect(status().isConflict());
        mvc.perform(put(path).with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("operation", "UPDATE", "expectedVersion", 1,
                                "startedOn", today, "plannedEndOn", today.minusDays(1), "reason", "Conferência"))))
                .andExpect(status().isBadRequest());
        mvc.perform(get(base + "/employment-dates").with(auth).param("kind", "VACATION"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].employmentId").value(id))
                .andExpect(jsonPath("$.items[0].status").value("IN_PROGRESS"));
        mvc.perform(get(base + "/employment-dates").with(other)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(put(path).with(auth).contentType("application/json")
                        .content("{\"operation\":\"CANCEL\",\"expectedVersion\":1,\"reason\":\"Correção administrativa\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.period.status").value("CANCELLED"));
        mvc.perform(get(path + "/revisions").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].version").value(2)).andExpect(jsonPath("$.items[1].version").value(1));
        mvc.perform(get(base + "/employment-dates").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void approvesNoticeWithoutAutomaticTerminationAndRetainsRevocation() throws Exception {
        var actor = fixture();
        var requester = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        var reviewer = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "NOTICE_PERIODS", "READ", "CANCEL_DIRECT");
        grantRolePermissions(requester, "NOTICE_PERIODS", "READ", "REQUEST_CREATE");
        grantRolePermissions(requester, "VACATIONS", "READ", "REQUEST_CREATE");
        grantRolePermissions(reviewer, "NOTICE_PERIODS", "READ", "APPROVE");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var requestAuth = jwt().jwt(token -> token.subject(requester.userId().toString()));
        var reviewAuth = jwt().jwt(token -> token.subject(reviewer.userId().toString()));
        String base = "/api/v1/company/workforce";
        var response = mvc.perform(post(base + "/employments").with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("employeeId", actor.employeeId(), "startedOn", FIRST_DAY))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        String id = json.readTree(response.getContentAsString()).get("id").asText();
        String periods = base + "/employments/" + id + "/periods/NOTICE_PERIOD";
        String path = periods + "/" + UUID.randomUUID();
        String payload = json.writeValueAsString(Map.of("operation", "CREATE", "expectedVersion", 0,
                "startedOn", FIRST_DAY, "plannedEndOn", FIRST_DAY, "reason", "Registro administrativo"));
        var pending = mvc.perform(put(path).with(requestAuth).contentType("application/json").content(payload))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.mode").value("REQUEST_APPROVAL"))
                .andReturn().getResponse();
        String requestId = json.readTree(pending.getContentAsString()).get("changeRequestId").asText();
        var vacationPending = mvc.perform(put(path.replace("/NOTICE_PERIOD/", "/VACATION/")).with(requestAuth)
                        .contentType("application/json").content(payload)).andExpect(status().isAccepted())
                .andReturn().getResponse();
        assertThat(json.readTree(vacationPending.getContentAsString()).get("changeRequestId").asText())
                .isNotEqualTo(requestId);
        mvc.perform(put(path).with(requestAuth).contentType("application/json").content(payload))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.changeRequestId").value(requestId));
        mvc.perform(get(periods).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(post("/api/v1/company/change-requests/" + requestId + "/approve").with(reviewAuth)
                .contentType("application/json").content("{}")).andExpect(status().isOk());
        mvc.perform(get(base + "/employment-dates").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("END_PASSED"));
        assertThat(workforce.findEmployment(actor.companyId(), UUID.fromString(id)).orElseThrow().endedOn()).isNull();
        mvc.perform(put(path).with(auth).contentType("application/json")
                        .content("{\"operation\":\"CANCEL\",\"expectedVersion\":1,\"reason\":\"Revogação registrada\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.period.status").value("REVOKED"));
        mvc.perform(get(periods).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("REVOKED"));
    }

    private void assertTermCommand(String path,
            org.springframework.test.web.servlet.request.RequestPostProcessor auth, long version,
            String operation, String type, LocalDate plannedEndOn, int expectedStatus) throws Exception {
        var request = Map.of("expectedVersion", version, "operation", operation,
                "contractType", type, "plannedEndOn", plannedEndOn);
        mvc.perform(put(path).with(auth).contentType("application/json").content(json.writeValueAsString(request)))
                .andExpect(status().is(expectedStatus));
    }

    @Test
    void attachesPrivatePhotosWithRevisionAndKeepsWithdrawnMetadata() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        var requester = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "WORK_DIARY", "READ", "CREATE_DIRECT", "UPDATE_DIRECT");
        grantRolePermissions(outsider, "WORK_DIARY", "READ", "UPDATE_DIRECT");
        grantRolePermissions(requester, "WORK_DIARY", "REQUEST_UPDATE");
        grantDiaryOperations(requester.companyId(), requester.workId(), requester.userId(), WorkOperation.UPDATE);
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.READ, WorkOperation.CREATE,
                WorkOperation.UPDATE, WorkOperation.CLOSE);
        configureZone(actor);
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var otherAuth = jwt().jwt(token -> token.subject(outsider.userId().toString()));
        var requestAuth = jwt().jwt(token -> token.subject(requester.userId().toString()));
        String path = diaryPath(actor.workId());
        String photos = path + "/photos";
        String activityId = UUID.randomUUID().toString();
        String occurrenceId = UUID.randomUUID().toString();
        var activity = Map.of("id", activityId, "description", "Montagem", "entries", List.of());
        var occurrence = Map.of("id", occurrenceId, "description", "Conferência");
        String diary = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "activities", List.of(activity),
                "occurrences", List.of(occurrence)));
        mvc.perform(post(path).with(auth).contentType("application/json").content(diary)).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/company/works/" + actor.workId() + "/diary/operations").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photoEvidenceSupported").value(true))
                .andExpect(jsonPath("$.itemPhotoEvidenceSupported").value(true))
                .andExpect(jsonPath("$.occurrenceTimingSupported").value(true));

        byte[] bytes = photoBytes("png");
        var file = new MockMultipartFile("file", "private-original.png", "image/png", bytes);
        String operation = UUID.randomUUID().toString();
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0").with(auth))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0")
                        .param("activityId", activityId).param("occurrenceId", occurrenceId).with(auth))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0")
                        .param("activityId", UUID.randomUUID().toString()).with(auth))
                .andExpect(status().isNotFound());
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "1")
                        .param("activityId", activityId).with(auth))
                .andExpect(status().isConflict());
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0").with(requestAuth))
                .andExpect(status().isForbidden());
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "fake.png", "image/png", new byte[]{8}))
                        .param("operationId", operation).param("expectedRevision", "0").param("activityId", activityId).with(auth))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart(photos).file(new MockMultipartFile("file", "large.png", "image/png", new byte[8 * 1024 * 1024 + 1]))
                        .param("operationId", operation).param("expectedRevision", "0").param("activityId", activityId).with(auth))
                .andExpect(status().is(413));
        var created = mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0")
                        .param("activityId", activityId).with(auth))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.revision").value(0))
                .andExpect(jsonPath("$.activityId").value(activityId)).andExpect(jsonPath("$.occurrenceId").isEmpty())
                .andExpect(jsonPath("$.contentType").value("image/png")).andExpect(jsonPath("$.originalFilename").doesNotExist())
                .andExpect(jsonPath("$.storageKey").doesNotExist()).andReturn();
        var photoId = UUID.fromString(json.readTree(created.getResponse().getContentAsString()).get("id").asText());
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0")
                        .param("activityId", activityId).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(photoId.toString()));
        var replacement = new MockMultipartFile("file", "evidence.jpg", "image/jpeg", photoBytes("jpeg"));
        mvc.perform(multipart(photos).file(replacement).param("operationId", operation).param("expectedRevision", "0")
                        .param("activityId", activityId).with(auth))
                .andExpect(status().isConflict());
        mvc.perform(multipart(photos).file(file).param("operationId", operation).param("expectedRevision", "0")
                        .param("occurrenceId", occurrenceId).with(auth))
                .andExpect(status().isConflict());
        mvc.perform(multipart(photos).file(replacement).param("operationId", UUID.randomUUID().toString()).param("expectedRevision", "0")
                        .param("occurrenceId", occurrenceId).with(auth))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.occurrenceId").value(occurrenceId));
        mvc.perform(get(photos).param("occurrenceId", occurrenceId).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].occurrenceId").value(occurrenceId));
        mvc.perform(get(photos + "/" + photoId + "/content").with(auth))
                .andExpect(status().isOk()).andExpect(content().bytes(bytes))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        mvc.perform(get(photos).with(otherAuth)).andExpect(status().isNotFound());
        mvc.perform(get(photos + "/" + photoId + "/content").with(otherAuth)).andExpect(status().isNotFound());
        var separate = new Fixture(actor.companyId(), createWork(actor.companyId()), actor.userId(), actor.employeeId());
        grantDiaryOperations(separate.companyId(), separate.workId(), separate.userId(), WorkOperation.READ, WorkOperation.CREATE);
        configureZone(separate);
        mvc.perform(post(diaryPath(separate.workId())).with(auth).contentType("application/json").content(diary))
                .andExpect(status().isCreated());
        mvc.perform(get(diaryPath(separate.workId()) + "/photos/" + photoId + "/content").with(auth))
                .andExpect(status().isNotFound());

        String corrected = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0,
                "reason", "Conferência", "activities", List.of(activity), "occurrences", List.of()));
        mvc.perform(put(path).with(auth).contentType("application/json").content(corrected)).andExpect(status().isOk());
        mvc.perform(get(photos).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get(photos).param("activityId", activityId).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(photoId.toString())).andExpect(jsonPath("$[0].revision").value(0));
        mvc.perform(get(photos).param("occurrenceId", occurrenceId).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_diary_photo WHERE company_id = ?", Integer.class,
                actor.companyId())).isEqualTo(2);
        mvc.perform(get(photos).param("activityId", activityId).param("revision", "0").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(photoId.toString()));
        mvc.perform(multipart(photos).file(file).param("operationId", UUID.randomUUID().toString()).param("expectedRevision", "1")
                        .param("occurrenceId", occurrenceId).with(auth))
                .andExpect(status().isNotFound());
        mvc.perform(put(photos + "/" + photoId + "/withdraw").with(auth).contentType("application/json")
                        .content("{\"expectedRevision\":1,\"reason\":\"Foto equivocada\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.withdrawalReason").value("Foto equivocada"));
        mvc.perform(get(photos).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(photos).param("activityId", activityId).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(photos).param("revision", "0").param("activityId", activityId).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(photoId.toString())).andExpect(jsonPath("$[0].withdrawnAt").isNotEmpty());
        mvc.perform(get(photos + "/" + photoId + "/content").with(auth)).andExpect(status().isNotFound());
        String closure = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "expectedRevision", 1,
                "reason", "Revisão concluída"));
        mvc.perform(post(path + "/close").with(auth).contentType("application/json").content(closure))
                .andExpect(status().isOk());
        mvc.perform(multipart(photos).file(replacement).param("operationId", UUID.randomUUID().toString())
                        .param("expectedRevision", "2").param("activityId", activityId).with(auth))
                .andExpect(status().isConflict());
        UUID diaryId = jdbc.queryForObject("SELECT id FROM work_diary WHERE company_id = ? AND work_id = ?", UUID.class,
                actor.companyId(), actor.workId());
        UUID generalPhoto = UUID.randomUUID();
        String legacyKey = "companies/" + actor.companyId() + "/work-diaries/" + diaryId + "/photos/" + generalPhoto;
        storage.store(legacyKey, bytes);
        try {
            jdbc.update("""
                    INSERT INTO work_diary_photo (id, company_id, work_id, diary_id, revision, operation_id, content_type,
                        size_bytes, sha256, uploaded_by, uploaded_at)
                    VALUES (?, ?, ?, ?, 0, ?, 'image/png', ?, ?, ?, CURRENT_TIMESTAMP)
                    """, generalPhoto, actor.companyId(), actor.workId(), diaryId, UUID.randomUUID(), bytes.length,
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), actor.userId());
            mvc.perform(get(photos).with(auth)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
            mvc.perform(get(photos + "/" + generalPhoto + "/content").with(auth))
                    .andExpect(status().isOk()).andExpect(content().bytes(bytes));
            mvc.perform(get(photos).param("activityId", activityId).param("revision", "0").with(auth))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        } finally {
            storage.delete(legacyKey);
        }
        jdbc.update("UPDATE work_access_grant SET revoked_at = CURRENT_TIMESTAMP WHERE work_id = ? AND operation = 'READ'",
                actor.workId());
        mvc.perform(get(photos).param("revision", "0").with(auth)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForList("SELECT action FROM audit_event WHERE entity_id = ? ORDER BY occurred_at", String.class, photoId))
                .containsExactly("CREATE", "VIEW_SENSITIVE", "DEACTIVATE");
    }

    private static byte[] photoBytes(String format) throws Exception {
        try (var output = new ByteArrayOutputStream()) {
            assertThat(ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), format, output)).isTrue();
            return output.toByteArray();
        }
    }

    @Test
    void assignsEmployeesByWorkAndStartDateAndKeepsTheirHistoryOnTransfer() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        UUID otherWork = createWork(actor.companyId());
        UUID secondEmployee = createEmployee(actor.companyId());
        List<UUID> employees = List.of(actor.employeeId(), secondEmployee).stream().sorted().toList();
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        tenantContext.setCurrentTenant(new TenantContext(actor.userId(), actor.companyId()));
        try {
            administration.recordEmployment(employees.getFirst(), FIRST_DAY, null);
        } finally {
            tenantContext.clear();
        }
        String assignments = "/api/v1/company/workforce/assignments";
        String initialBatch = json.writeValueAsString(Map.of("workId", actor.workId(), "employeeIds", employees,
                "startedOn", FIRST_DAY));
        mvc.perform(post(assignments + "/batch").with(auth).contentType("application/json").content(initialBatch))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("EMPLOYMENT_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_assignment WHERE work_id = ?", Integer.class,
                actor.workId())).isZero();

        tenantContext.setCurrentTenant(new TenantContext(actor.userId(), actor.companyId()));
        try {
            administration.recordEmployment(employees.getLast(), FIRST_DAY, null);
        } finally {
            tenantContext.clear();
        }
        var created = mvc.perform(post(assignments + "/batch").with(auth).contentType("application/json").content(initialBatch))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.length()").value(2)).andReturn();
        mvc.perform(post(assignments + "/batch").with(auth).contentType("application/json").content(initialBatch))
                .andExpect(status().isCreated()).andExpect(jsonPath("$[0].endedOn").isEmpty());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_assignment WHERE work_id = ?", Integer.class,
                actor.workId())).isEqualTo(2);

        String transfer = json.writeValueAsString(Map.of("workId", otherWork, "employeeIds", List.of(employees.getFirst()),
                "startedOn", FIRST_DAY.plusDays(1)));
        mvc.perform(post(assignments + "/batch").with(auth).contentType("application/json").content(transfer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.reason").value("ASSIGNMENT_PERIOD_CONFLICT"));
        String assignmentId = json.readTree(created.getResponse().getContentAsString()).get(0).get("id").asText();
        mvc.perform(put(assignments + "/" + assignmentId + "/end").with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("endedOn", FIRST_DAY, "expectedVersion", 0))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.endedOn").value(FIRST_DAY.toString()));
        mvc.perform(post(assignments + "/batch").with(auth).contentType("application/json").content(transfer))
                .andExpect(status().isCreated()).andExpect(jsonPath("$[0].workId").value(otherWork.toString()));
        String foreignEmployee = json.writeValueAsString(Map.of("workId", actor.workId(),
                "employeeIds", List.of(outsider.employeeId()), "startedOn", FIRST_DAY));
        mvc.perform(post(assignments + "/batch").with(auth).contentType("application/json").content(foreignEmployee))
                .andExpect(status().isNotFound());
    }

    @Test
    void givesAnExistingOwnerTheActiveCatalogAndDiaryAccessWithoutWorksGrant() throws Exception {
        var owner = fixture();
        var foreign = fixture();
        UUID teammate = createUser(owner.companyId());
        UUID protectedRole = UUID.randomUUID();
        jdbc.update("UPDATE company_user SET company_owner = TRUE WHERE user_id = ?", owner.userId());
        jdbc.update("INSERT INTO access_role (id, company_id, name, system_protected) VALUES (?, ?, ?, TRUE)",
                protectedRole, owner.companyId(), "Company Administrator");
        jdbc.update("INSERT INTO user_role (id, user_id, role_id, company_id) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), owner.userId(), protectedRole, owner.companyId());
        grantRolePermissions(owner, "ROLES", "READ");
        var auth = jwt().jwt(token -> token.subject(owner.userId().toString()));
        var teammateAuth = jwt().jwt(token -> token.subject(teammate.toString()));
        String workforcePath = "/api/v1/company/workforce";
        String operations = "/api/v1/company/works/" + owner.workId() + "/diary/operations";
        String training = "/api/v1/company/employees/" + owner.employeeId() + "/training-records";
        int activePermissions = jdbc.queryForObject("SELECT count(*) FROM permission WHERE active", Integer.class);
        String[] catalog = jdbc.queryForList("SELECT module || '.' || action FROM permission WHERE active",
                String.class).toArray(String[]::new);

        mvc.perform(get("/api/v1/auth/me").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.containsInAnyOrder(catalog)));
        mvc.perform(get("/api/v1/company/access/roles").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.systemProtected == true)].permissionIds")
                        .value(org.hamcrest.Matchers.contains(org.hamcrest.Matchers.hasSize(activePermissions))));
        mvc.perform(get(training).with(auth)).andExpect(status().isOk());
        mvc.perform(get(training).with(teammateAuth)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/company/employees/" + foreign.employeeId() + "/training-records").with(auth))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/auth/me").with(teammateAuth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions").isEmpty());
        mvc.perform(get(workforcePath + "/employments").param("employeeId", owner.employeeId().toString())
                        .with(teammateAuth))
                .andExpect(status().isForbidden());
        // Decisão do usuário (08/12/2026): o proprietário usa o Diário sem estar na equipe da obra.
        mvc.perform(get(operations).with(auth)).andExpect(status().isOk());
        mvc.perform(post(workforcePath + "/employments").with(auth).contentType("application/json")
                        .content(json.writeValueAsString(Map.of("employeeId", owner.employeeId(), "startedOn", FIRST_DAY))))
                .andExpect(status().isCreated());

        var grant = Map.of("workId", owner.workId(), "userId", owner.userId(),
                "operation", "READ", "startsAt", RECORDED_AT);
        mvc.perform(post(workforcePath + "/grants").with(auth).contentType("application/json")
                        .content(json.writeValueAsString(grant)))
                .andExpect(status().isCreated());
        mvc.perform(get(operations).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.operations.length()").value(WorkOperation.values().length))
                .andExpect(jsonPath("$.operations[*].operation").value(org.hamcrest.Matchers.hasItem("READ")));
        grantDiaryOperations(owner.companyId(), owner.workId(), owner.userId(), WorkOperation.CREATE, WorkOperation.UPDATE);
        mvc.perform(get(operations).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.operations[?(@.mode == 'DIRECT')].operation")
                        .value(org.hamcrest.Matchers.hasItems("CREATE", "UPDATE")));
        var foreignGrant = Map.of("workId", foreign.workId(), "userId", owner.userId(),
                "operation", "READ", "startsAt", RECORDED_AT);
        mvc.perform(post(workforcePath + "/grants").with(auth).contentType("application/json")
                        .content(json.writeValueAsString(foreignGrant)))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM role_permission WHERE role_id = ?", Integer.class,
                protectedRole)).isZero();

        UUID newPermission = UUID.randomUUID();
        jdbc.update("INSERT INTO permission (id, module, action, active) VALUES (?, 'EMPLOYEES', 'EXPORT', TRUE)", newPermission);
        try {
            mvc.perform(get("/api/v1/auth/me").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.hasItem("EMPLOYEES.EXPORT")));
        } finally {
            jdbc.update("DELETE FROM permission WHERE id = ?", newPermission);
        }

        jdbc.update("UPDATE permission SET active = FALSE WHERE module = 'EMPLOYEES' AND action = 'VIEW_TRAINING_RECORDS'");
        try {
            mvc.perform(get(training).with(auth)).andExpect(status().isForbidden());
            mvc.perform(get("/api/v1/auth/me").with(auth)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.not(
                            org.hamcrest.Matchers.hasItem("EMPLOYEES.VIEW_TRAINING_RECORDS"))));
        } finally {
            jdbc.update("UPDATE permission SET active = TRUE WHERE module = 'EMPLOYEES' AND action = 'VIEW_TRAINING_RECORDS'");
        }
        jdbc.update("UPDATE user_role SET active = FALSE WHERE role_id = ? AND user_id = ?", protectedRole, owner.userId());
        mvc.perform(get(training).with(auth)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/auth/me").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.contains("ROLES.READ")));
    }

    @Test
    void recordsMultiplePeopleWithOneSourceOfMinutesAndPreservesClosedRevisions() throws Exception {
        var first = fixture();
        var foreign = fixture();
        var sameTenantElsewhere = createWork(first.companyId());
        UUID colleague = createEmployee(first.companyId());
        jdbc.update("UPDATE employee SET user_id = ?, full_name = 'Clara Diário' WHERE id = ?", first.userId(), first.employeeId());
        grantRolePermissions(first, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(first, "WORK_DIARY", "READ", "CREATE_DIRECT", "UPDATE_DIRECT");
        grantRolePermissions(first, "AUDIT", "READ");
        grantRolePermissions(foreign, "WORK_DIARY", "READ");
        grantRolePermissions(foreign, "AUDIT", "READ");
        grantDiaryOperations(first.companyId(), first.workId(), first.userId(), WorkOperation.READ, WorkOperation.CREATE,
                WorkOperation.UPDATE, WorkOperation.CLOSE, WorkOperation.REOPEN, WorkOperation.REGISTER_OCCASIONAL);
        registerWorkTime(first, first.employeeId(), true);
        registerWorkTime(first, colleague, false);
        configureZone(first);
        UUID serviceId = createService(first.companyId(), first.workId());
        UUID activityId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        var entry1 = Map.of("id", UUID.randomUUID(), "employeeId", first.employeeId(), "minutes", 180);
        var entry2 = Map.of("id", UUID.randomUUID(), "employeeId", colleague, "minutes", 120, "occasionalReason", "Apoio");
        var activity = Map.of("id", activityId, "description", "Montagem", "serviceId", serviceId,
                "entries", List.of(entry1, entry2));
        var occurrence = Map.of("id", UUID.randomUUID(), "activityId", activityId, "description", "Paralisação", "delayReason", "Chuva");
        String body = json.writeValueAsString(Map.of("operationId", operationId, "activities", List.of(activity),
                "occurrences", List.of(occurrence)));
        String path = diaryPath(first.workId());
        mvc.perform(post(path).with(jwt().jwt(token -> token.subject(first.userId().toString())))
                .contentType("application/json").content(body)).andExpect(status().isCreated());
        mvc.perform(post(path).with(jwt().jwt(token -> token.subject(first.userId().toString())))
                .contentType("application/json").content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.replay").value(true));
        mvc.perform(get(path).with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalMinutes").value(300))
                .andExpect(jsonPath("$.activities[0].entries.length()").value(2))
                .andExpect(jsonPath("$.occurrences[0].delayReason").value("Chuva"));
        mvc.perform(get(path).with(jwt().jwt(token -> token.subject(foreign.userId().toString()))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/company/works/" + first.workId() + "/diary/audit")
                        .with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].actorDisplayName").value("Clara Diário"))
                .andExpect(jsonPath("$[0].actorId").value(first.userId().toString()))
                .andExpect(jsonPath("$[0].actorEmail").doesNotExist());
        mvc.perform(get("/api/v1/company/works/" + first.workId() + "/diary/audit")
                        .with(jwt().jwt(token -> token.subject(foreign.userId().toString()))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/company/works/" + sameTenantElsewhere + "/diary/audit")
                        .with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isNotFound());
        mvc.perform(get(diaryPath(sameTenantElsewhere)).with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/company/works/" + first.workId() + "/diary/" + FIRST_DAY.minusDays(1))
                        .with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isNoContent());

        String transition = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0, "reason", "Conferido"));
        mvc.perform(post(path + "/close").with(jwt().jwt(token -> token.subject(first.userId().toString())))
                .contentType("application/json").content(transition)).andExpect(status().isOk());
        String reopen = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "expectedRevision", 1, "reason", "Ajuste"));
        mvc.perform(post(path + "/reopen").with(jwt().jwt(token -> token.subject(first.userId().toString())))
                .contentType("application/json").content(reopen)).andExpect(status().isOk());
        mvc.perform(get(path + "/revisions/1").with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.closed").value(true)).andExpect(jsonPath("$.totalMinutes").value(300));
        String staleCorrection = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0,
                "reason", "Ajuste obsoleto", "activities", List.of(activity), "occurrences", List.of(occurrence)));
        mvc.perform(put(path).with(jwt().jwt(token -> token.subject(first.userId().toString())))
                .contentType("application/json").content(staleCorrection)).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/company/works/" + first.workId() + "/diary/time-summary")
                .param("from", FIRST_DAY.toString()).param("through", FIRST_DAY.toString())
                .with(jwt().jwt(token -> token.subject(first.userId().toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        grantRolePermissions(first, "WORKS", "READ");
        grantRolePermissions(first, "REPORTING", "READ");
        grantRolePermissions(first, "PAYABLES", "READ");
        grantRolePermissions(first, "RECEIVABLES", "READ");
        grantDiaryOperations(first.companyId(), first.workId(), first.userId(), WorkOperation.READ_FINANCIAL);
        String resultPath = "/api/v1/company/works/" + first.workId() + "/diary/managerial-result";
        var auth = jwt().jwt(token -> token.subject(first.userId().toString()));
        mvc.perform(get(resultPath).param("currency", "BRL").param("from", FIRST_DAY.toString())
                        .param("to", FIRST_DAY.toString()).with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labor.personMinutes").value(300))
                .andExpect(jsonPath("$.labor.directPersonMinutes").value(0))
                .andExpect(jsonPath("$.labor.estimateCoverage").value("NO_APPROVED_RATE"))
                .andExpect(jsonPath("$.labor.estimatedCost").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.children[0].labor.personMinutes").value(300))
                .andExpect(jsonPath("$.children[0].children[0].serviceId").value(serviceId.toString()))
                .andExpect(jsonPath("$.children[0].children[0].labor.directPersonMinutes").value(300))
                .andExpect(jsonPath("$.projected.coverage").value("NO_PERMISSION"))
                .andExpect(jsonPath("$.recordedCash.result").value("0.00"));
        mvc.perform(get(resultPath).param("currency", "BRL").param("from", FIRST_DAY.toString())
                        .param("to", FIRST_DAY.toString()).param("referenceHourlyRate", "60.00").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labor.referenceHourlyRate").value("60.00"))
                .andExpect(jsonPath("$.labor.timeCoverage").value("PARTIAL"))
                .andExpect(jsonPath("$.labor.estimateCoverage").value("PARTIAL"))
                .andExpect(jsonPath("$.labor.estimatedCost").value("300.00"))
                .andExpect(jsonPath("$.labor.directEstimatedCost").value("0.00"))
                .andExpect(jsonPath("$.children[0].children[0].labor.directEstimatedCost").value("300.00"))
                .andExpect(jsonPath("$.recordedCash.result").value("0.00"));
        mvc.perform(get(resultPath).param("currency", "USD").param("from", FIRST_DAY.toString())
                        .param("to", FIRST_DAY.toString()).param("referenceHourlyRate", "60.00").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labor.timeCoverage").value("NO_RECORDS"))
                .andExpect(jsonPath("$.labor.personMinutes").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.labor.estimatedCost").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.children").isEmpty());
        mvc.perform(get(resultPath).param("currency", "BRL").param("from", FIRST_DAY.toString())
                        .param("to", FIRST_DAY.toString()).param("referenceHourlyRate", "6e1").with(auth))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing_installment WHERE company_id = ?", Integer.class,
                first.companyId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payable WHERE company_id = ?", Integer.class,
                first.companyId())).isZero();
    }

    @Test
    void versionsObservedActivityAndStoppageWithoutCreatingPersonMinutes() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        UUID colleague = createEmployee(actor.companyId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "WORK_DIARY", "READ", "CREATE_DIRECT", "UPDATE_DIRECT");
        grantRolePermissions(outsider, "WORK_DIARY", "READ");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.READ,
                WorkOperation.CREATE, WorkOperation.UPDATE);
        configureZone(actor);
        registerWorkTime(actor, actor.employeeId(), true);
        registerWorkTime(actor, colleague, false);
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        var activityId = UUID.randomUUID();
        var occurrenceId = UUID.randomUUID();
        var legacyActivity = Map.of("id", activityId, "description", "Montagem", "entries", List.of());
        var activity = new java.util.HashMap<String, Object>(legacyActivity);
        activity.put("timing", Map.of("start", "2026-10-01T09:00:00-03:00"));
        activity.put("participants", List.of(Map.of("employeeId", actor.employeeId()),
                Map.of("employeeId", colleague, "occasionalReason", "Apoio")));
        var plainOccurrence = Map.of("id", occurrenceId, "description", "Chuva observada");
        var occurrence = new java.util.HashMap<String, Object>(plainOccurrence);
        occurrence.put("stoppage", Map.of("start", "2026-10-01T10:00:00-03:00",
                "crewDepartedAt", "2026-10-01T11:15:00-03:00"));
        occurrence.put("timing", Map.of("start", "2026-10-01T09:45:00-03:00", "end", "2026-10-01T11:30:00-03:00"));
        var change = Map.of("operationId", UUID.randomUUID(), "activities", List.of(activity),
                "occurrences", List.of(occurrence), "weatherConditions", List.of("CLOUDY", "RAIN"));
        String path = diaryPath(actor.workId());
        mvc.perform(post(path).with(auth).contentType("application/json").content(json.writeValueAsString(change)))
                .andExpect(status().isNotFound());
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.REGISTER_OCCASIONAL);
        mvc.perform(post(path).with(auth).contentType("application/json").content(json.writeValueAsString(change)))
                .andExpect(status().isCreated());
        mvc.perform(post(path).with(auth).contentType("application/json").content(json.writeValueAsString(change)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replay").value(true));
        mvc.perform(get(path).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activities[0].participants.length()").value(2))
                .andExpect(jsonPath("$.activities[0].timing.startsAt").value("2026-10-01T12:00:00Z"))
                .andExpect(jsonPath("$.activities[0].timing.endsAt").isEmpty())
                .andExpect(jsonPath("$.totalMinutes").isEmpty())
                .andExpect(jsonPath("$.weatherConditions[1]").value("RAIN"))
                .andExpect(jsonPath("$.occurrences[0].delayReason").isEmpty())
                .andExpect(jsonPath("$.occurrences[0].timing.durationMinutes").value(105))
                .andExpect(jsonPath("$.occurrences[0].stoppage.durationMinutes").value(75))
                .andExpect(jsonPath("$.occurrences[0].stoppage.status").value("CREW_DEPARTED_WITHOUT_RESUMING"));
        mvc.perform(get(path).with(jwt().jwt(token -> token.subject(outsider.userId().toString()))))
                .andExpect(status().isNotFound());

        var legacyCorrection = Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0, "reason", "Conferência",
                "activities", List.of(legacyActivity), "occurrences", List.of(plainOccurrence));
        mvc.perform(put(path).with(auth).contentType("application/json").content(json.writeValueAsString(legacyCorrection)))
                .andExpect(status().isOk());
        mvc.perform(get(path).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.activities[0].participants.length()").value(2))
                .andExpect(jsonPath("$.occurrences[0].stoppage.durationMinutes").value(75))
                .andExpect(jsonPath("$.weatherConditions.length()").value(2));

        var correction = Map.of("operationId", UUID.randomUUID(), "expectedRevision", 1, "reason", "Corrigir a ocorrência",
                "activities", List.of(legacyActivity), "occurrences", List.of(
                        Map.of("id", occurrenceId, "description", "Chuva observada", "clearStoppage", true)));
        mvc.perform(put(path).with(auth).contentType("application/json").content(json.writeValueAsString(correction)))
                .andExpect(status().isOk());
        mvc.perform(get(path).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.occurrences[0].stoppage").isEmpty())
                .andExpect(jsonPath("$.occurrences[0].timing.durationMinutes").value(105));
        mvc.perform(get(path + "/revisions/0").with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.occurrences[0].stoppage.crewDepartedAt").value("2026-10-01T14:15:00Z"));
        var ongoing = Map.of("id", occurrenceId, "description", "Aguardando retomada",
                "timing", Map.of("start", "2026-10-01T09:45:00-03:00"),
                "stoppage", Map.of("start", "2026-10-01T10:00:00-03:00"));
        var ongoingChange = Map.of("operationId", UUID.randomUUID(), "expectedRevision", 2, "reason", "Revisar observação",
                "activities", List.of(legacyActivity), "occurrences", List.of(ongoing));
        mvc.perform(put(path).with(auth).contentType("application/json").content(json.writeValueAsString(ongoingChange)))
                .andExpect(status().isOk());
        mvc.perform(get(path).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.occurrences[0].stoppage.status").value("ONGOING"))
                .andExpect(jsonPath("$.occurrences[0].timing.durationMinutes").isEmpty())
                .andExpect(jsonPath("$.occurrences[0].stoppage.durationMinutes").isEmpty());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_time_effective WHERE company_id = ?", Integer.class,
                actor.companyId())).isZero();
    }

    @Test
    void appliesARequestOnlyAfterAReviewerWithTheWorksScopeApprovesIt() throws Exception {
        var requester = fixture();
        var reviewer = new Fixture(requester.companyId(), requester.workId(), createUser(requester.companyId()), requester.employeeId());
        grantRolePermissions(requester, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(requester, "WORK_DIARY", "READ", "REQUEST_CREATE");
        grantRolePermissions(reviewer, "WORK_DIARY", "APPROVE", "READ");
        registerWorkTime(requester, requester.employeeId(), true);
        grantDiaryOperations(requester.companyId(), requester.workId(), requester.userId(), WorkOperation.READ, WorkOperation.CREATE);
        configureZone(requester);
        var entry = Map.of("id", UUID.randomUUID(), "employeeId", requester.employeeId(),
                "start", "2026-10-01T09:00:00-03:00", "end", "2026-10-01T10:00:00-03:00");
        var activity = Map.of("id", UUID.randomUUID(), "description", "Revisar", "entries", List.of(entry),
                "timing", Map.of("start", "2026-10-01T09:00:00-03:00", "end", "2026-10-01T11:00:00-03:00"));
        String body = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "activities", List.of(activity),
                "occurrences", List.of(Map.of("id", UUID.randomUUID(), "description", "Retomada",
                        "timing", Map.of("start", "2026-10-01T09:55:00-03:00", "end", "2026-10-01T10:25:00-03:00"),
                        "stoppage", Map.of("start", "2026-10-01T10:00:00-03:00", "resumedAt", "2026-10-01T10:15:00-03:00"))),
                "weatherConditions", List.of("SUNNY")));
        String path = diaryPath(requester.workId());
        String pending = mvc.perform(post(path).with(jwt().jwt(token -> token.subject(requester.userId().toString())))
                .contentType("application/json").content(body)).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String approval = "/api/v1/company/change-requests/" + json.readTree(pending).get("changeRequestId").asText() + "/approve";
        mvc.perform(get(path).with(jwt().jwt(token -> token.subject(requester.userId().toString()))))
                .andExpect(status().isNoContent());
        mvc.perform(post(approval).with(jwt().jwt(token -> token.subject(reviewer.userId().toString())))
                .contentType("application/json").content("{}")).andExpect(status().isNotFound());
        grantDiaryOperations(reviewer.companyId(), reviewer.workId(), reviewer.userId(), WorkOperation.APPROVE);
        grantRolePermissions(reviewer, "AUDIT", "READ");
        grantDiaryOperations(reviewer.companyId(), reviewer.workId(), reviewer.userId(), WorkOperation.READ);
        mvc.perform(get("/api/v1/company/change-requests?status=PENDING").with(jwt().jwt(token -> token.subject(reviewer.userId().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].entity.displayName").value(org.hamcrest.Matchers.startsWith("Diário de 01/10/2026")));
        mvc.perform(post(approval).with(jwt().jwt(token -> token.subject(reviewer.userId().toString())))
                .contentType("application/json").content("{}")).andExpect(status().isOk());
        mvc.perform(get(path).with(jwt().jwt(token -> token.subject(requester.userId().toString()))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalMinutes").value(60))
                .andExpect(jsonPath("$.activities[0].participants[0].employeeId").value(requester.employeeId().toString()))
                .andExpect(jsonPath("$.activities[0].timing.endsAt").value("2026-10-01T14:00:00Z"))
                .andExpect(jsonPath("$.weatherConditions[0]").value("SUNNY"))
                .andExpect(jsonPath("$.occurrences[0].stoppage.status").value("RESUMED"))
                .andExpect(jsonPath("$.occurrences[0].timing.durationMinutes").value(30))
                .andExpect(jsonPath("$.occurrences[0].stoppage.durationMinutes").value(15));
        jdbc.update("UPDATE work_access_grant SET revoked_at = CURRENT_TIMESTAMP WHERE company_id = ? AND user_id = ? AND operation = 'READ'",
                requester.companyId(), requester.userId());
        mvc.perform(get(path + "/revisions/0").with(jwt().jwt(token -> token.subject(requester.userId().toString()))))
                .andExpect(status().isNotFound());

        String nextPath = "/api/v1/company/works/" + requester.workId() + "/diary/" + FIRST_DAY.plusDays(1);
        String nextBody = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "activities", List.of(),
                "occurrences", List.of(), "noExecutionReason", "Chuva forte"));
        String nextPending = mvc.perform(post(nextPath).with(jwt().jwt(token -> token.subject(requester.userId().toString())))
                .contentType("application/json").content(nextBody))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String nextApproval = "/api/v1/company/change-requests/" + json.readTree(nextPending).get("changeRequestId").asText() + "/approve";
        jdbc.update("UPDATE work_access_grant SET revoked_at = CURRENT_TIMESTAMP WHERE company_id = ? AND user_id = ? AND operation = 'CREATE'",
                requester.companyId(), requester.userId());
        mvc.perform(post(nextApproval).with(jwt().jwt(token -> token.subject(reviewer.userId().toString())))
                .contentType("application/json").content("{}")).andExpect(status().isNotFound());
    }

    @Test
    void comparesAnApprovedPlanAndAnExplicitlySelectedDiaryRevision() throws Exception {
        var actor = fixture();
        var reviewer = new Fixture(actor.companyId(), actor.workId(), createUser(actor.companyId()), actor.employeeId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "WORK_DIARY", "READ", "REQUEST_UPDATE", "CREATE_DIRECT");
        grantRolePermissions(reviewer, "WORK_DIARY", "APPROVE");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.READ, WorkOperation.PLAN,
                WorkOperation.CREATE, WorkOperation.CLOSE);
        grantDiaryOperations(reviewer.companyId(), reviewer.workId(), reviewer.userId(), WorkOperation.APPROVE);
        configureZone(actor);
        registerWorkTime(actor, actor.employeeId(), true);
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        String path = diaryPath(actor.workId());
        String comparison = path + "/comparison";
        UUID milestoneId = UUID.randomUUID();
        String body = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "expectedVersion", 0,
                "reason", "Plano", "schedules", List.of(Map.of("plannedPersonMinutes", 120,
                        "plannedStart", "2026-10-01T08:00:00-03:00", "plannedEnd", "2026-10-01T10:00:00-03:00",
                        "milestones", List.of(Map.of("id", milestoneId, "title", "Conclusão", "dueOn", "2026-09-30"))))));
        String pending = mvc.perform(put(path + "/plan").with(auth).contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        mvc.perform(put(path + "/plan").with(auth).contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.replay").value(true));
        mvc.perform(get(comparison).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.schedules.length()").value(0));
        String approval = "/api/v1/company/change-requests/" + json.readTree(pending).get("changeRequestId").asText() + "/approve";
        mvc.perform(post(approval).with(jwt().jwt(token -> token.subject(reviewer.userId().toString())))
                .contentType("application/json").content("{}")).andExpect(status().isOk());
        mvc.perform(get(comparison).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.planVersion").value(1))
                .andExpect(jsonPath("$.schedules[0].time.actualPersonMinutes").value(org.hamcrest.Matchers.nullValue()));

        var entry = Map.of("id", UUID.randomUUID(), "employeeId", actor.employeeId(),
                "start", "2026-10-01T08:30:00-03:00", "end", "2026-10-01T10:00:00-03:00");
        var activity = Map.of("id", UUID.randomUUID(), "description", "Execução geral", "entries", List.of(entry));
        var occurrences = List.of(Map.of("id", UUID.randomUUID(), "description", "Chuva", "delayReason", "Clima"),
                Map.of("id", UUID.randomUUID(), "description", "Espera por material", "delayReason", "Logística"));
        mvc.perform(post(path).with(auth).contentType("application/json").content(json.writeValueAsString(Map.of(
                "operationId", UUID.randomUUID(), "activities", List.of(activity), "occurrences", occurrences))))
                .andExpect(status().isCreated());
        grantRolePermissions(actor, "WORK_DIARY", "UPDATE_DIRECT");
        mvc.perform(post(path + "/close").with(auth).contentType("application/json").content(json.writeValueAsString(Map.of(
                "operationId", UUID.randomUUID(), "expectedRevision", 0, "reason", "Conferido")))).andExpect(status().isOk());
        var observed = Map.of("id", milestoneId, "title", "Conclusão", "dueOn", "2026-09-30",
                "completionDiaryDate", "2026-10-01", "completionDiaryRevision", 1);
        var revised = Map.of("operationId", UUID.randomUUID(), "expectedVersion", 1, "reason", "Conclusão observada",
                "schedules", List.of(Map.of("plannedPersonMinutes", 120, "plannedStart", "2026-10-01T08:00:00-03:00",
                        "plannedEnd", "2026-10-01T10:00:00-03:00", "milestones", List.of(observed))));
        mvc.perform(put(path + "/plan").with(auth).contentType("application/json").content(json.writeValueAsString(revised)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
        mvc.perform(get(comparison).with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.schedules[0].time.startDelayMinutes").value(30))
                .andExpect(jsonPath("$.schedules[0].time.personMinutesDifference").value(-30))
                .andExpect(jsonPath("$.schedules[0].milestones[0].scheduleDelayDays").value(1))
                .andExpect(jsonPath("$.occurrences.length()").value(2));
        mvc.perform(get(comparison).param("planVersion", "1").param("diaryRevision", "0").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.planVersion").value(1))
                .andExpect(jsonPath("$.diaryRevision").value(0))
                .andExpect(jsonPath("$.schedules[0].milestones[0].scheduleDelayDays").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get(diaryPath(createWork(actor.companyId())) + "/comparison").with(auth)).andExpect(status().isNotFound());
        var outsider = fixture();
        grantRolePermissions(outsider, "WORK_DIARY", "READ");
        mvc.perform(get(comparison).with(jwt().jwt(token -> token.subject(outsider.userId().toString()))))
                .andExpect(status().isNotFound());
    }

    @Test
    void readsTheWorkResultOncePerOriginWithoutExposingUnassignedServiceMargins() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        var secondWork = createWork(actor.companyId());
        grantRolePermissions(actor, "WORKS", "READ");
        grantRolePermissions(actor, "REPORTING", "READ");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.READ, WorkOperation.READ_FINANCIAL);
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        String path = "/api/v1/company/works/" + actor.workId() + "/diary/managerial-result";
        mvc.perform(get(path).param("currency", "BRL").param("from", "2026-10-01").param("to", "2026-10-02").with(auth))
                .andExpect(status().isForbidden());

        grantRolePermissions(actor, "BILLING", "READ");
        grantRolePermissions(actor, "PAYABLES", "READ");
        grantRolePermissions(actor, "INVOICES", "READ");
        grantRolePermissions(actor, "RECEIVABLES", "READ");
        UUID service = createService(actor.companyId(), actor.workId());
        UUID contract = jdbc.queryForObject("SELECT contract_id FROM contract_service WHERE id = ?", UUID.class, service);
        UUID installment = billing(actor, contract, service, 1500, "OPEN", "ACTIVE");
        billing(actor, contract, service, 700, "DRAFT", "DRAFT");
        billing(actor, contract, service, 500, "CANCELLED", "CANCELLED");
        UUID operating = payable(actor, actor.workId(), contract, null, "WORK", 600, "BRL");
        payable(actor, actor.workId(), null, null, "WORK", 40, "BRL");
        payable(actor, secondWork, null, null, "WORK", 700, "BRL");
        payable(actor, null, null, null, "COMPANY", 100, "BRL");
        payable(actor, actor.workId(), null, null, "WORK", 900, "USD");
        UUID invoice = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO invoice (id, company_id, contract_id, number, issued_on, total_amount, status)
                VALUES (?, ?, ?, 'fin-fixture', DATE '2026-10-01', 1500, 'REGISTERED')
                """, invoice, actor.companyId(), contract);
        UUID tax = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tax_obligation (id, company_id, invoice_id, contract_id, name, due_on, amount, treatment, created_at)
                VALUES (?, ?, ?, ?, 'Independent test charge', DATE '2026-10-31', 80, 'PAYABLE_BY_COMPANY',
                    TIMESTAMPTZ '2026-10-01 12:00:00Z')
                """, tax, actor.companyId(), invoice, contract);
        payable(actor, actor.workId(), contract, tax, "WORK", 80, "BRL");
        UUID receivable = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO receivable (id, company_id, contract_id, billing_installment_id, financial_group_id, due_on, original_amount)
                VALUES (?, ?, ?, ?, ?, DATE '2026-10-31', 1500)
                """, receivable, actor.companyId(), contract, installment, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO tax_obligation (id, company_id, invoice_id, contract_id, receivable_id, name, due_on, amount, treatment, created_at)
                VALUES (?, ?, ?, ?, ?, 'Retenção sintética', DATE '2026-10-31', 10, 'WITHHELD_BY_CUSTOMER',
                    TIMESTAMPTZ '2026-10-01 12:00:00Z'),
                    (?, ?, ?, ?, NULL, 'Informativo sintético', DATE '2026-10-31', 20, 'INFORMATIONAL',
                    TIMESTAMPTZ '2026-10-01 12:00:00Z')
                """, UUID.randomUUID(), actor.companyId(), invoice, contract, receivable,
                UUID.randomUUID(), actor.companyId(), invoice, contract);
        UUID receipt = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO receivable_settlement (id, company_id, receivable_id, contract_id, received_on, amount, payment_method)
                VALUES (?, ?, ?, ?, DATE '2026-10-01', 300, 'PIX')
                """, receipt, actor.companyId(), receivable, contract);
        jdbc.update("""
                INSERT INTO receivable_settlement (id, company_id, receivable_id, contract_id, received_on, amount,
                    payment_method, entry_type, reversal_of_settlement_id)
                VALUES (?, ?, ?, ?, DATE '2026-10-02', -300, 'PIX', 'REVERSAL', ?)
                """, UUID.randomUUID(), actor.companyId(), receivable, contract, receipt);
        UUID allocation = jdbc.queryForObject("SELECT id FROM billing_allocation WHERE billing_installment_id = ?", UUID.class, installment);
        UUID item = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO invoice_item (id, company_id, invoice_id, contract_id, billing_allocation_id, contract_service_id,
                    allocated_amount, status)
                VALUES (?, ?, ?, ?, ?, ?, 1500, 'REGISTERED')
                """, item, actor.companyId(), invoice, contract, allocation, service);
        UUID exactReceipt = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO receivable_settlement (id, company_id, receivable_id, contract_id, received_on, amount, payment_method)
                VALUES (?, ?, ?, ?, DATE '2026-10-01', 60, 'PIX')
                """, exactReceipt, actor.companyId(), receivable, contract);
        jdbc.update("""
                INSERT INTO invoice_settlement_line (id, company_id, contract_id, receivable_id, settlement_id, invoice_id,
                    invoice_item_id, billing_allocation_id, amount)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 60)
                """, UUID.randomUUID(), actor.companyId(), contract, receivable, exactReceipt, invoice, item, allocation);
        UUID payment = payment(actor, operating, 100, FIRST_DAY, null);
        payment(actor, operating, -100, FIRST_DAY.plusDays(1), payment);
        mvc.perform(get(path).param("currency", "BRL").param("to", "2026-11-02").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.from").value("2026-10-01"))
                .andExpect(jsonPath("$.projected.hasFacts").value(true))
                .andExpect(jsonPath("$.projected.result").value("780.00"))
                .andExpect(jsonPath("$.recordedCash.hasFacts").value(true))
                .andExpect(jsonPath("$.projected.withheldTax").value("10.00"))
                .andExpect(jsonPath("$.projected.informationalTax").value("20.00"));
        mvc.perform(get(path).param("currency", "BRL").param("from", "2026-11-01").param("to", "2026-11-02").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projected.hasFacts").value(false))
                .andExpect(jsonPath("$.projected.result").value("0.00"))
                .andExpect(jsonPath("$.recordedCash.hasFacts").value(false));
        mvc.perform(get(path).param("currency", "EUR").param("to", "2026-11-02").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.from").value("2026-11-02"))
                .andExpect(jsonPath("$.projected.hasFacts").value(false));
        var dayOne = get(path).param("currency", "BRL").param("from", "2026-10-01").param("to", "2026-10-01")
                .param("referenceHourlyRate", "60.00");
        mvc.perform(dayOne.with(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.projected.result").value("780.00"))
                .andExpect(jsonPath("$.projected.margin").value("52.00"))
                .andExpect(jsonPath("$.projected.tax").value("80.00"))
                .andExpect(jsonPath("$.projected.directExpense").value("40.00"))
                .andExpect(jsonPath("$.recordedCash.result").value("260.00"))
                .andExpect(jsonPath("$.labor.timeCoverage").value("NO_PERMISSION"))
                .andExpect(jsonPath("$.labor.referenceHourlyRate").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.children[0].projected.coverage").value("PARTIAL"))
                .andExpect(jsonPath("$.children[0].projected.attributedResult").value("820.00"))
                .andExpect(jsonPath("$.children[0].children[0].projected.attributedResult").value("1500.00"))
                .andExpect(jsonPath("$.children[0].children[0].recordedCash.income").value("60.00"));
        mvc.perform(get(path).param("currency", "BRL").param("from", "2026-10-02").param("to", "2026-10-02").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.recordedCash.result").value("-200.00"));
        mvc.perform(get(path).param("contractId", contract.toString()).param("currency", "BRL")
                .param("from", "2026-10-01").param("to", "2026-10-01").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projected.attributedResult").value("820.00"))
                .andExpect(jsonPath("$.recordedCash.result").value("260.00"));
        mvc.perform(get(path).param("contractId", contract.toString()).param("serviceId", service.toString())
                .param("currency", "BRL").param("from", "2026-10-01").param("to", "2026-10-01").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projected.coverage").value("PARTIAL"))
                .andExpect(jsonPath("$.projected.result").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.recordedCash.coverage").value("PARTIAL"))
                .andExpect(jsonPath("$.recordedCash.income").value("60.00"))
                .andExpect(jsonPath("$.effectiveLaborCostCoverage").value("NO_RECONCILED_SOURCE"));
        mvc.perform(get(path).param("currency", "USD").param("from", "2026-10-01").param("to", "2026-10-01").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projected.result").value("-900.00"));
        mvc.perform(get(path).param("currency", "BRL").param("from", "2026-10-01").param("to", "2026-10-02")
                .with(jwt().jwt(token -> token.subject(outsider.userId().toString())))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/company/works/" + secondWork + "/diary/managerial-result")
                .param("currency", "BRL").param("from", "2026-10-01").param("to", "2026-10-02").with(auth))
                .andExpect(status().isNotFound());
    }

    @Test
    void countsNightEntriesInTheCompanyDayOfTheWorkResult() throws Exception {
        var actor = fixture();
        grantRolePermissions(actor, "WORKS", "READ");
        grantRolePermissions(actor, "REPORTING", "READ");
        grantRolePermissions(actor, "BILLING", "READ");
        grantRolePermissions(actor, "PAYABLES", "READ");
        grantRolePermissions(actor, "INVOICES", "READ");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.READ_FINANCIAL);
        UUID service = createService(actor.companyId(), actor.workId());
        UUID contract = jdbc.queryForObject("SELECT contract_id FROM contract_service WHERE id = ?", UUID.class, service);
        // 30/09 às 23h30 em São Paulo já é 01/10 em UTC.
        String night = "2026-10-01 02:30:00Z";
        billing(actor, contract, service, 1500, "OPEN", "ACTIVE", night);
        payable(actor, actor.workId(), null, null, "WORK", 40, "BRL", night);
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        String path = "/api/v1/company/works/" + actor.workId() + "/diary/managerial-result";
        mvc.perform(get(path).param("currency", "BRL").param("to", "2026-09-30").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.from").value("2026-09-30"))
                .andExpect(jsonPath("$.projected.income").value("1500.00"))
                .andExpect(jsonPath("$.projected.expense").value("40.00"));
        mvc.perform(get(path).param("currency", "BRL").param("from", "2026-10-01").param("to", "2026-10-01").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.projected.hasFacts").value(false));
    }

    @Test
    void estimatesReferenceLaborSeparatelyAcrossTwoContractsAndGeneralActivity() throws Exception {
        var actor = fixture();
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "WORK_DIARY", "READ", "CREATE_DIRECT", "UPDATE_DIRECT");
        grantRolePermissions(actor, "WORKS", "READ");
        grantRolePermissions(actor, "REPORTING", "READ");
        grantRolePermissions(actor, "PAYABLES", "READ");
        grantRolePermissions(actor, "RECEIVABLES", "READ");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.READ, WorkOperation.CREATE,
                WorkOperation.CLOSE, WorkOperation.READ_FINANCIAL);
        registerWorkTime(actor, actor.employeeId(), true);
        configureZone(actor);
        UUID firstService = createService(actor.companyId(), actor.workId());
        UUID firstContract = jdbc.queryForObject("SELECT contract_id FROM contract_service WHERE id = ?", UUID.class, firstService);
        UUID secondService = UUID.randomUUID();
        jdbc.update("INSERT INTO contract_service (id, company_id, contract_id, name) VALUES (?, ?, ?, 'Serviço B')",
                secondService, actor.companyId(), firstContract);
        UUID otherService = createService(actor.companyId(), actor.workId());
        var activities = List.of(laborActivity(actor.employeeId(), firstService, 90),
                laborActivity(actor.employeeId(), secondService, 30), laborActivity(actor.employeeId(), otherService, 30),
                laborActivity(actor.employeeId(), null, 60));
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        String day = diaryPath(actor.workId());
        mvc.perform(post(day).with(auth).contentType("application/json").content(json.writeValueAsString(
                Map.of("operationId", UUID.randomUUID(), "activities", activities, "occurrences", List.of()))))
                .andExpect(status().isCreated());
        mvc.perform(post(day + "/close").with(auth).contentType("application/json").content(json.writeValueAsString(
                Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0, "reason", "Conferido"))))
                .andExpect(status().isOk());
        String path = "/api/v1/company/works/" + actor.workId() + "/diary/managerial-result";
        mvc.perform(get(path).param("currency", "BRL").param("from", FIRST_DAY.toString())
                        .param("to", FIRST_DAY.toString()).param("referenceHourlyRate", "60").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labor.personMinutes").value(210))
                .andExpect(jsonPath("$.labor.estimateCoverage").value("REFERENCE_RATE"))
                .andExpect(jsonPath("$.labor.estimatedCost").value("210.00"))
                .andExpect(jsonPath("$.labor.directEstimatedCost").value("60.00"))
                .andExpect(jsonPath("$.children[*].labor.estimatedCost")
                        .value(org.hamcrest.Matchers.containsInAnyOrder("120.00", "30.00")))
                .andExpect(jsonPath("$.children[*].children[*].labor.estimatedCost")
                        .value(org.hamcrest.Matchers.containsInAnyOrder("90.00", "30.00", "30.00")));
        mvc.perform(get(path).param("contractId", firstContract.toString()).param("serviceId", secondService.toString())
                        .param("currency", "BRL").param("from", FIRST_DAY.toString()).param("to", FIRST_DAY.toString())
                        .param("referenceHourlyRate", "60.01").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labor.estimatedCost").value("30.01"))
                .andExpect(jsonPath("$.children").isEmpty());
        String nextDay = "/api/v1/company/works/" + actor.workId() + "/diary/" + FIRST_DAY.plusDays(1);
        mvc.perform(post(nextDay).with(auth).contentType("application/json").content(json.writeValueAsString(
                Map.of("operationId", UUID.randomUUID(), "activities", List.of(), "occurrences", List.of(),
                        "noExecutionReason", "Sem execução registrada"))))
                .andExpect(status().isCreated());
        mvc.perform(post(nextDay + "/close").with(auth).contentType("application/json").content(json.writeValueAsString(
                Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0, "reason", "Conferido",
                        "noExecutionReason", "Sem execução registrada")))).andExpect(status().isOk());
        mvc.perform(get(path).param("currency", "BRL").param("from", FIRST_DAY.plusDays(1).toString())
                        .param("to", FIRST_DAY.plusDays(1).toString()).param("referenceHourlyRate", "60").with(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.labor.personMinutes").value(0))
                .andExpect(jsonPath("$.labor.estimateCoverage").value("REFERENCE_RATE"))
                .andExpect(jsonPath("$.labor.estimatedCost").value("0.00"));
    }

    private static Map<String, Object> laborActivity(UUID employee, UUID service, int minutes) {
        var entry = Map.of("id", UUID.randomUUID(), "employeeId", employee, "minutes", minutes);
        var activity = new java.util.HashMap<String, Object>(Map.of("id", UUID.randomUUID(), "description", "Atividade",
                "entries", List.of(entry)));
        if (service != null) {
            activity.put("serviceId", service);
        }
        return activity;
    }

    @Test
    void listsAdministrableWorkforceRecordsAndOnlyTheUsersEffectiveDiaryOperations() throws Exception {
        var actor = fixture();
        var outsider = fixture();
        UUID secondWork = createWork(actor.companyId());
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS", "MANAGE_ROLES");
        grantRolePermissions(actor, "WORK_DIARY", "READ", "REQUEST_CREATE");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(),
                WorkOperation.READ, WorkOperation.CREATE, WorkOperation.UPDATE, WorkOperation.READ_FINANCIAL);
        registerWorkTime(actor, actor.employeeId(), true);
        var auth = jwt().jwt(token -> token.subject(actor.userId().toString()));
        String base = "/api/v1/company/workforce";
        mvc.perform(get(base + "/employments").param("employeeId", actor.employeeId().toString()).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].employeeId").value(actor.employeeId().toString()));
        mvc.perform(get(base + "/assignments").param("workId", actor.workId().toString())
                .param("from", "2026-10-01").param("through", "2026-10-02").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].employeeName").value("Fixture"))
                .andExpect(jsonPath("$[0].assignment.version").value(0));
        mvc.perform(get(base + "/grants").param("workId", actor.workId().toString())
                .param("userId", actor.userId().toString()).param("limit", "1").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].grant.userId").value(actor.userId().toString()));
        mvc.perform(get(base + "/grants").param("workId", outsider.workId().toString()).with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/company/works/" + actor.workId() + "/diary/operations").with(auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fieldObservationsSupported").value(true))
                .andExpect(jsonPath("$.operations.length()").value(2))
                .andExpect(jsonPath("$.operations[1].operation").value("CREATE"))
                .andExpect(jsonPath("$.operations[1].mode").value("REQUEST_APPROVAL"));
        mvc.perform(get("/api/v1/company/works/" + secondWork + "/diary/operations").with(auth))
                .andExpect(status().isNotFound());
    }

    private static final String NOON = "2026-10-01 12:00:00Z";

    private UUID billing(Fixture actor, UUID contract, UUID service, int amount, String status, String allocationStatus) {
        return billing(actor, contract, service, amount, status, allocationStatus, NOON);
    }

    private UUID billing(Fixture actor, UUID contract, UUID service, int amount, String status, String allocationStatus,
                         String createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO billing_installment (id, company_id, contract_id, due_on, status, created_at)
                VALUES (?, ?, ?, DATE '2026-10-31', ?, CAST(? AS TIMESTAMPTZ))
                """, id, actor.companyId(), contract, status, createdAt);
        jdbc.update("""
                INSERT INTO billing_allocation (id, company_id, billing_installment_id, contract_id, contract_service_id,
                    allocated_amount, status, allocation_type)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'SERVICE')
                """, UUID.randomUUID(), actor.companyId(), id, contract, service, amount, allocationStatus);
        return id;
    }

    private UUID payable(Fixture actor, UUID work, UUID contract, UUID tax, String scope, int amount, String currency) {
        return payable(actor, work, contract, tax, scope, amount, currency, NOON);
    }

    private UUID payable(Fixture actor, UUID work, UUID contract, UUID tax, String scope, int amount, String currency,
                         String createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO payable_financial_group (id, company_id) VALUES (?, ?)", id, actor.companyId());
        jdbc.update("""
                INSERT INTO payable (id, company_id, financial_group_id, financial_scope, work_id, contract_id, tax_obligation_id,
                    reference, due_on, original_amount, currency, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'fixture', DATE '2026-10-31', ?, ?, CAST(? AS TIMESTAMPTZ))
                """, id, actor.companyId(), id, scope, work, contract, tax, amount, currency, createdAt);
        return id;
    }

    private UUID payment(Fixture actor, UUID payable, int amount, LocalDate day, UUID reversal) {
        UUID operation = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO payable_settlement_operation (company_id, operation_id, payable_id, fingerprint)
                VALUES (?, ?, ?, repeat('0', 64))
                """, actor.companyId(), operation, payable);
        jdbc.update("""
                INSERT INTO payable_settlement (id, company_id, payable_id, operation_id, reversal_of_id, amount, effective_on,
                    payment_method, recorded_by, recorded_at, justification)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PIX', ?, CURRENT_TIMESTAMP, 'synthetic fixture')
                """, id, actor.companyId(), payable, operation, reversal, amount, day, actor.userId());
        return id;
    }

    @Test
    void concurrentCreationWithDistinctIntentsProducesOnlyOneDiary() throws Exception {
        var actor = fixture();
        grantRolePermissions(actor, "WORKFORCE", "MANAGE_USERS");
        grantRolePermissions(actor, "WORK_DIARY", "CREATE_DIRECT");
        grantDiaryOperations(actor.companyId(), actor.workId(), actor.userId(), WorkOperation.CREATE);
        configureZone(actor);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var requests = List.of(pool.submit(() -> createAtBarrier(actor, barrier)),
                    pool.submit(() -> createAtBarrier(actor, barrier)));
            assertThat(List.of(requests.get(0).get(15, TimeUnit.SECONDS), requests.get(1).get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM work_diary WHERE company_id = ? AND work_id = ?",
                Integer.class, actor.companyId(), actor.workId())).isEqualTo(1);
    }

    private int createAtBarrier(Fixture actor, CyclicBarrier barrier) throws Exception {
        String body = json.writeValueAsString(Map.of("operationId", UUID.randomUUID(), "activities", List.of(),
                "occurrences", List.of(), "noExecutionReason", "Chuva forte"));
        barrier.await(10, TimeUnit.SECONDS);
        return mvc.perform(post(diaryPath(actor.workId())).with(jwt().jwt(token -> token.subject(actor.userId().toString())))
                .contentType("application/json").content(body)).andReturn().getResponse().getStatus();
    }
    @Test
    void appliesOnlyAuthorizedWorkforceChangesAndAuditsTheirActor() {
        Fixture first = fixture();
        Fixture second = fixture();
        tenantContext.setCurrentTenant(new TenantContext(first.userId(), first.companyId()));
        try {
            assertThatThrownBy(() -> administration.recordEmployment(first.employeeId(), FIRST_DAY, null))
                    .isInstanceOf(AccessDeniedException.class);
            grantRolePermissions(first, "WORKFORCE", "MANAGE_USERS");
            assertThatThrownBy(() -> administration.recordEmployment(second.employeeId(), FIRST_DAY, null))
                    .isInstanceOf(ApiException.class);
            var employment = administration.recordEmployment(first.employeeId(), FIRST_DAY, null);
            assertThatThrownBy(() -> administration.grantAccess(first.workId(), first.userId(), WorkOperation.CREATE,
                    RECORDED_AT, null)).isInstanceOf(AccessDeniedException.class);
            var assignment = administration.recordAssignment(first.workId(), employment.id(), FIRST_DAY, null);
            assertThatThrownBy(() -> administration.recordAssignment(createWork(first.companyId()), employment.id(),
                    LAST_DAY, null)).isInstanceOf(ApiException.class);
            assertThatThrownBy(() -> administration.endEmployment(employment.id(), LAST_DAY, employment.version()))
                    .isInstanceOf(ApiException.class).hasMessageContaining("Registre a saída dele na Equipe da obra");
            administration.endAssignment(assignment.id(), LAST_DAY, assignment.version());
            administration.endEmployment(employment.id(), LAST_DAY, employment.version());
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM audit_event WHERE company_id = ? AND entity_id = ? AND actor_user_id = ?
                    """, Integer.class, first.companyId(), employment.id(), first.userId())).isEqualTo(2);
        } finally {
            tenantContext.clear();
        }
    }

    @Test
    void resolvesTheHistoricalEmploymentAndDistinguishesAnAssignmentFromOccasionalParticipation() {
        Fixture first = fixture();
        Fixture second = fixture();
        UUID otherWork = createWork(first.companyId());
        UUID firstEmployment = UUID.randomUUID();
        workforce.insertEmployment(first.companyId(),
                new EmployeeEmployment(firstEmployment, first.employeeId(), FIRST_DAY, null, 0L),
                first.userId(), RECORDED_AT);
        assertThat(workforce.endEmployment(first.companyId(), firstEmployment, LAST_DAY, 1L)).isFalse();
        assertThat(workforce.endEmployment(first.companyId(), firstEmployment, LAST_DAY, 0L)).isTrue();
        assertThat(workforce.hasEmploymentOverlap(first.companyId(), first.employeeId(), LAST_DAY, null)).isTrue();
        assertThat(workforce.hasEmploymentOverlap(first.companyId(), first.employeeId(), LAST_DAY.plusDays(1), null)).isFalse();
        UUID readmission = UUID.randomUUID();
        workforce.insertEmployment(first.companyId(),
                new EmployeeEmployment(readmission, first.employeeId(), LAST_DAY.plusDays(2), null, 0L),
                first.userId(), RECORDED_AT);

        UUID assignment = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO work_assignment (id, company_id, work_id, employee_id, employment_id,
                    started_on, ended_on, recorded_by_user_id, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, assignment, first.companyId(), first.workId(), first.employeeId(), firstEmployment,
                FIRST_DAY, LAST_DAY, first.userId(), RECORDED_AT.atOffset(ZoneOffset.UTC));

        var position = workforce.findPosition(first.companyId(), first.workId(), first.employeeId(), LAST_DAY).orElseThrow();
        assertThat(position.employmentId()).isEqualTo(firstEmployment);
        assertThat(position.assignmentId()).isEqualTo(assignment);
        var occasional = workforce.findPosition(first.companyId(), otherWork, first.employeeId(), LAST_DAY).orElseThrow();
        assertThat(occasional.isOccasional()).isTrue();
        assertThat(occasional.assignedToOtherWork()).isTrue();
        assertThat(workforce.findPosition(first.companyId(), first.workId(), first.employeeId(), LAST_DAY.plusDays(1))).isEmpty();
        assertThat(workforce.findPosition(first.companyId(), first.workId(), first.employeeId(), LAST_DAY.plusDays(2)))
                .hasValueSatisfying(current -> assertThat(current.employmentId()).isEqualTo(readmission));
        assertThat(workforce.findPosition(first.companyId(), second.workId(), first.employeeId(), LAST_DAY)).isEmpty();
        assertThat(workforce.findEmployment(second.companyId(), firstEmployment)).isEmpty();
        assertThat(workforce.hasAssignmentAfter(first.companyId(), firstEmployment, LAST_DAY.minusDays(1))).isTrue();
    }

    @Test
    void checksGrantOperationWorkTenantExpiryAndRevocation() {
        Fixture first = fixture();
        Fixture second = fixture();
        UUID otherWork = createWork(first.companyId());
        String insertGrant = """
                INSERT INTO work_access_grant (id, company_id, work_id, user_id, operation,
                    starts_at, ends_at, granted_by_user_id, granted_at)
                VALUES (?, ?, ?, ?, 'CREATE', ?, ?, ?, ?)
                """;
        var startsAt = RECORDED_AT.atOffset(ZoneOffset.UTC);
        var endsAt = startsAt.plusSeconds(60);
        UUID grantId = UUID.randomUUID();
        jdbc.update(insertGrant, grantId, first.companyId(), first.workId(), first.userId(),
                startsAt, endsAt, first.userId(), startsAt);

        assertThat(workforce.hasGrant(first.companyId(), first.workId(), first.userId(), WorkOperation.CREATE, RECORDED_AT)).isTrue();
        assertThat(workforce.hasGrant(first.companyId(), otherWork, first.userId(), WorkOperation.CREATE, RECORDED_AT)).isFalse();
        assertThat(workforce.hasGrant(second.companyId(), first.workId(), first.userId(), WorkOperation.CREATE, RECORDED_AT)).isFalse();
        assertThat(workforce.hasGrant(first.companyId(), first.workId(), first.userId(), WorkOperation.READ, RECORDED_AT)).isFalse();
        assertThat(workforce.hasGrant(first.companyId(), first.workId(), first.userId(), WorkOperation.CREATE, endsAt.toInstant())).isFalse();
        assertThatThrownBy(() -> jdbc.update(insertGrant, UUID.randomUUID(), first.companyId(), first.workId(),
                second.userId(), startsAt, endsAt, first.userId(), startsAt))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("UPDATE work_access_grant SET revoked_at = ? WHERE id = ?", startsAt.plusSeconds(30), grantId);
        assertThat(workforce.hasGrant(first.companyId(), first.workId(), first.userId(), WorkOperation.CREATE,
                RECORDED_AT.plusSeconds(31))).isFalse();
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

    private void grantDiaryOperations(UUID companyId, UUID workId, UUID userId, WorkOperation... operations) {
        for (WorkOperation operation : operations) {
            jdbc.update("""
                    INSERT INTO work_access_grant (id, company_id, work_id, user_id, operation, starts_at,
                        granted_by_user_id, granted_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), companyId, workId, userId, operation.name(),
                    RECORDED_AT.atOffset(ZoneOffset.UTC), userId, RECORDED_AT.atOffset(ZoneOffset.UTC));
        }
    }

    private void configureZone(Fixture fixture) throws Exception {
        mvc.perform(put("/api/v1/company/works/" + fixture.workId() + "/diary/time-zone")
                .with(jwt().jwt(token -> token.subject(fixture.userId().toString())))
                .contentType("application/json").content("{\"timeZone\":\"America/Sao_Paulo\"}"))
                .andExpect(status().isOk());
    }

    private void registerWorkTime(Fixture fixture, UUID employee, boolean assigned) {
        tenantContext.setCurrentTenant(new TenantContext(fixture.userId(), fixture.companyId()));
        try {
            var employment = administration.recordEmployment(employee, FIRST_DAY, null);
            if (assigned) {
                administration.recordAssignment(fixture.workId(), employment.id(), FIRST_DAY, null);
            }
        } finally {
            tenantContext.clear();
        }
    }

    private static String diaryPath(UUID workId) {
        return "/api/v1/company/works/" + workId + "/diary/" + FIRST_DAY;
    }

    private UUID createService(UUID companyId, UUID workId) {
        UUID contractId = UUID.randomUUID();
        UUID serviceId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO contract (id, company_id, work_id, name, status, currency)
                VALUES (?, ?, ?, 'Contrato', 'ACTIVE', 'BRL')
                """, contractId, companyId, workId);
        jdbc.update("INSERT INTO contract_service (id, company_id, contract_id, name) VALUES (?, ?, ?, 'Serviço')",
                serviceId, companyId, contractId);
        return serviceId;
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
