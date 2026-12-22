package com.renovar.canteiro.io.workdiary;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Classificação da ocorrência, emissão do PDF do período e conferência pública. */
@AutoConfigureMockMvc
class DiaryReportIntegrationTest extends AbstractPostgresIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private StorageProvider storage;

    private UUID company;
    private UUID work;
    private UUID owner;

    @BeforeEach
    void createOwnerWithWork() throws Exception {
        company = UUID.randomUUID();
        jdbc.update("INSERT INTO company (id, corporate_name, trade_name, document, email) VALUES (?, 'Razão', 'Construtora Teste', ?, ?)",
                company, company.toString().substring(0, 12), company + "@example.test");
        owner = user(true);
        work = work("Galpão Norte");
        send("PUT", "/time-zone", Map.of("timeZone", "America/Sao_Paulo")).andExpect(status().isOk());
    }

    @Test
    void keepsClassificationWhenOmittedReplacesItWhenSentAndRejectsQuarterDays() throws Exception {
        String id = UUID.randomUUID().toString();
        var classified = Map.of("id", id, "description", "Chuva forte",
                "classification", Map.of("cause", "RAIN", "responsibility", "NONE", "impactDays", 1.5));
        send("POST", "/2026-10-01", diary(null, List.of(classified))).andExpect(status().isCreated());
        current("/2026-10-01").andExpect(jsonPath("$.occurrences[0].classification.cause").value("RAIN"))
                .andExpect(jsonPath("$.occurrences[0].classification.responsibility").value("NONE"))
                .andExpect(jsonPath("$.occurrences[0].classification.impactDays").value(1.5));

        send("PUT", "/2026-10-01", diary(0, List.of(Map.of("id", id, "description", "Chuva muito forte"))))
                .andExpect(status().isOk());
        current("/2026-10-01").andExpect(jsonPath("$.occurrences[0].classification.impactDays").value(1.5));
        send("PUT", "/2026-10-01", diary(1, List.of(Map.of("id", id, "description", "Chuva",
                "classification", Map.of("impactDays", 0.3))))).andExpect(status().isBadRequest());
        send("PUT", "/2026-10-01", diary(1, List.of(Map.of("id", id, "description", "Chuva",
                "classification", Map.of("impactDays", -1))))).andExpect(status().isBadRequest());
        send("PUT", "/2026-10-01", diary(1, List.of(Map.of("id", id, "description", "Chuva", "classification", Map.of()))))
                .andExpect(status().isOk());
        current("/2026-10-01").andExpect(jsonPath("$.occurrences[0].classification").isEmpty());
        call(get(base() + "/2026-10-01/revisions/0"), owner).andExpect(status().isOk())
                .andExpect(jsonPath("$.occurrences[0].classification.cause").value("RAIN"));
    }

    @Test
    void keepsTheDeviceTimeAsInformationAndDropsAClockInTheFuture() throws Exception {
        var offline = new HashMap<>(diary(null, List.of()));
        offline.put("deviceRecordedAt", "2026-10-01T17:30:00-03:00");
        send("POST", "/2026-10-01", offline).andExpect(status().isCreated());
        current("/2026-10-01").andExpect(jsonPath("$.deviceRecordedAt").value("2026-10-01T20:30:00Z"));
        send("POST", "/2026-10-01", offline).andExpect(status().isOk());
        var ahead = new HashMap<>(diary(null, List.of()));
        ahead.put("deviceRecordedAt", "2099-01-01T00:00:00Z");
        send("POST", "/2026-10-02", ahead).andExpect(status().isCreated());
        current("/2026-10-02").andExpect(jsonPath("$.deviceRecordedAt").isEmpty());
    }

    @Test
    void issuesDownloadsAndPubliclyVerifiesTheSameFile() throws Exception {
        String rain = UUID.randomUUID().toString();
        String client = UUID.randomUUID().toString();
        send("POST", "/2026-10-01", diary(null, List.of(
                Map.of("id", rain, "description", "Chuva parou a montagem 🌧",
                        "classification", Map.of("cause", "RAIN", "responsibility", "NONE", "impactDays", 1)),
                Map.of("id", client, "description", "Acesso não liberado", "delayReason", "Portaria fechada",
                        "classification", Map.of("cause", "CLIENT_RELEASE", "responsibility", "CLIENT", "impactDays", 0.5)),
                Map.of("id", UUID.randomUUID(), "description", "Registro antigo")))).andExpect(status().isCreated());
        photo("/2026-10-01", client).andExpect(status().isCreated())
                .andExpect(jsonPath("$.deviceCapturedAt").value("2026-10-01T18:00:00Z"));
        send("POST", "/2026-10-01/close", Map.of("operationId", UUID.randomUUID(), "expectedRevision", 0, "reason", "Fim do dia"))
                .andExpect(status().isOk());

        JsonNode report = body(issue(Map.of("from", "2026-10-01", "through", "2026-10-03")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.filtered").value(false)));
        byte[] pdf = download(report);
        // Amostra para conferência visual, ignorada pelo Git.
        Files.createDirectories(Path.of("build/diary-report"));
        Files.write(Path.of("build/diary-report/amostra.pdf"), pdf);
        String text = text(pdf);
        assertThat(text).contains("Construtora Teste", "Galpão Norte", "01/10/2026 a 03/10/2026", report.get("code").asText(),
                "Chuva parou a montagem ?", "Liberação do cliente", "0,5 dia", "Portaria fechada", "Não classificada",
                "1 com diário, 2 sem diário", "Dia fechado", "não é o atraso oficial", "nem garante validade jurídica",
                "Hora informada pelo celular", "Entrou no sistema");
        assertThat(text).doesNotContain("Pessoa Sigilosa", "Fim do dia");

        String typed = report.get("code").asText().toLowerCase().replace("-", " ");
        mvc.perform(get("/api/v1/public/diary-reports/{code}", typed)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.companyName").value("Construtora Teste"))
                .andExpect(jsonPath("$.workName").value("Galpão Norte"))
                .andExpect(jsonPath("$.from").value("2026-10-01"))
                .andExpect(jsonPath("$.sha256").value(sha256(pdf)))
                .andExpect(jsonPath("$.length()").value(7));
        mvc.perform(get("/api/v1/public/diary-reports/{code}", "00000000000000000000")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/diary-reports/{code}", "x")).andExpect(status().isNotFound());

        // Corrigir o diário depois não muda o que já foi emitido.
        send("POST", "/2026-10-01/reopen", Map.of("operationId", UUID.randomUUID(), "expectedRevision", 1, "reason", "Corrigir"))
                .andExpect(status().isOk());
        assertThat(download(report)).isEqualTo(pdf);
        call(get(base() + "/reports"), owner).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        assertThatThrownBy(() -> jdbc.update("UPDATE work_diary_report SET sha256 = repeat('0', 64) WHERE company_id = ?", company))
                .hasMessageContaining("immutable");
    }

    @Test
    void declaresTheFilterAndHowManyOccurrencesWereLeftOut() throws Exception {
        send("POST", "/2026-10-01", diary(null, List.of(
                Map.of("id", UUID.randomUUID(), "description", "Falha nossa",
                        "classification", Map.of("cause", "EQUIPMENT", "responsibility", "COMPANY")),
                Map.of("id", UUID.randomUUID(), "description", "Acesso não liberado",
                        "classification", Map.of("cause", "CLIENT_RELEASE", "responsibility", "CLIENT", "impactDays", 2)))))
                .andExpect(status().isCreated());
        JsonNode report = body(issue(Map.of("from", "2026-10-01", "through", "2026-10-01", "responsibilities", List.of("CLIENT")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.filtered").value(true)));
        assertThat(text(download(report))).contains("PDF filtrado", "1 ocorrência do período ficou de fora", "Acesso não liberado")
                .doesNotContain("Falha nossa");
        mvc.perform(get("/api/v1/public/diary-reports/{code}", report.get("code").asText()))
                .andExpect(jsonPath("$.filtered").value(true));
    }

    @Test
    void marksATamperedPhotoInsteadOfPrintingIt() throws Exception {
        String id = UUID.randomUUID().toString();
        send("POST", "/2026-10-01", diary(null, List.of(Map.of("id", id, "description", "Com foto")))).andExpect(status().isCreated());
        String photo = body(photo("/2026-10-01", id).andExpect(status().isCreated())).get("id").asText();
        UUID diary = jdbc.queryForObject("SELECT id FROM work_diary WHERE work_id = ?", UUID.class, work);
        String key = "companies/" + company + "/work-diaries/" + diary + "/photos/" + photo;
        storage.delete(key);
        storage.store(key, new byte[]{1, 2, 3});
        JsonNode report = body(issue(Map.of("from", "2026-10-01", "through", "2026-10-01")).andExpect(status().isCreated()));
        assertThat(text(download(report))).contains("não passou na conferência");
    }

    @Test
    void requiresPermissionAndWorkAccessAndAValidPeriod() throws Exception {
        send("POST", "/2026-10-01", diary(null, List.of())).andExpect(status().isCreated());
        Map<String, Object> period = Map.of("from", "2026-10-01", "through", "2026-10-01");
        issue(Map.of("from", "2026-10-02", "through", "2026-10-01")).andExpect(status().isBadRequest());
        issue(Map.of("from", "2026-07-01", "through", "2026-10-02")).andExpect(status().isBadRequest());
        issue(Map.of("from", "2026-10-01", "through", "2026-10-02", "responsibilities", List.of("OUTRO")))
                .andExpect(status().isBadRequest());
        issue(Map.of("from", "2026-09-01", "through", "2026-09-02")).andExpect(status().isBadRequest());

        UUID reader = user(false);
        grant(reader, "READ");
        String issue = base() + "/reports/pdf";
        call(write("POST", issue, period), reader).andExpect(status().isNotFound());
        jdbc.update("""
                INSERT INTO work_access_grant (id, company_id, work_id, user_id, operation, starts_at, granted_by_user_id, granted_at)
                VALUES (?, ?, ?, ?, 'READ', TIMESTAMPTZ '2026-01-01Z', ?, TIMESTAMPTZ '2026-01-01Z')
                """, UUID.randomUUID(), company, work, reader, owner);
        call(write("POST", issue, period), reader).andExpect(status().isForbidden());
        call(get(base() + "/operations"), reader).andExpect(jsonPath("$.reportExportAllowed").value(false));
        grant(reader, "EXPORT");
        call(get(base() + "/operations"), reader).andExpect(jsonPath("$.reportExportAllowed").value(true))
                .andExpect(jsonPath("$.occurrenceClassificationSupported").value(true));
        JsonNode report = body(call(write("POST", issue, period), reader).andExpect(status().isCreated()));

        UUID otherWork = work("Outra obra");
        call(get("/api/v1/company/works/" + otherWork + "/diary/reports/" + report.get("id").asText() + "/pdf"), owner)
                .andExpect(status().isNotFound());
        mvc.perform(get(base() + "/reports")).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE company_id = ? AND entity_type = 'WorkDiaryReport'",
                Integer.class, company)).isEqualTo(1);
    }

    private Map<String, Object> diary(Integer revision, List<Map<String, Object>> occurrences) {
        var body = new HashMap<String, Object>();
        body.put("operationId", UUID.randomUUID());
        body.put("activities", List.of());
        body.put("occurrences", occurrences);
        body.put("noExecutionReason", "Sem frente de serviço");
        if (revision != null) {
            body.put("expectedRevision", revision);
            body.put("reason", "Correção");
        }
        return body;
    }

    private ResultActions current(String day) throws Exception {
        return call(get(base() + day), owner).andExpect(status().isOk());
    }

    private ResultActions photo(String day, String occurrence) throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB), "jpeg", output);
        return mvc.perform(multipart(base() + day + "/photos").file(new MockMultipartFile("file", "a.jpg", "image/jpeg", output.toByteArray()))
                .param("operationId", UUID.randomUUID().toString()).param("expectedRevision", "0")
                .param("occurrenceId", occurrence).param("deviceCapturedAt", "2026-10-01T15:00:00-03:00").with(as(owner)));
    }

    private ResultActions issue(Map<String, Object> request) throws Exception {
        return send("POST", "/reports/pdf", request);
    }

    private byte[] download(JsonNode report) throws Exception {
        return call(get(base() + "/reports/" + report.get("id").asText() + "/pdf"), owner).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsByteArray();
    }

    private static String text(byte[] pdf) throws Exception {
        try (var document = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(document).replaceAll("\\s+", " ");
        }
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private String base() {
        return "/api/v1/company/works/" + work + "/diary";
    }

    private ResultActions send(String method, String path, Map<String, Object> body) throws Exception {
        return call(write(method, base() + path, body), owner);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder write(String method, String path,
                                                                                         Map<String, Object> body) {
        return ("PUT".equals(method) ? put(path) : post(path)).contentType("application/json").content(json.writeValueAsString(body));
    }

    private ResultActions call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, UUID user)
            throws Exception {
        return mvc.perform(request.with(as(user)));
    }

    private static RequestPostProcessor as(UUID user) {
        return jwt().jwt(token -> token.subject(user.toString()));
    }

    private UUID user(boolean companyOwner) {
        UUID user = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO app_user (id, email, user_type, status, password_hash, password_changed_at)
                VALUES (?, ?, 'COMPANY', 'ACTIVE', 'synthetic-test-fixture', CURRENT_TIMESTAMP)
                """, user, user + "@example.test");
        jdbc.update("INSERT INTO company_user (id, company_id, user_id, company_owner) VALUES (?, ?, ?, ?)",
                UUID.randomUUID(), company, user, companyOwner);
        if (companyOwner) {
            UUID role = UUID.randomUUID();
            jdbc.update("INSERT INTO access_role (id, company_id, name, system_protected) VALUES (?, ?, 'Company Administrator', TRUE)",
                    role, company);
            jdbc.update("INSERT INTO user_role (id, user_id, role_id, company_id) VALUES (?, ?, ?, ?)", UUID.randomUUID(), user, role, company);
        }
        return user;
    }

    private void grant(UUID user, String action) {
        UUID role = UUID.randomUUID();
        jdbc.update("INSERT INTO access_role (id, company_id, name) VALUES (?, ?, ?)", role, company, role.toString());
        jdbc.update("INSERT INTO user_role (id, user_id, role_id, company_id) VALUES (?, ?, ?, ?)", UUID.randomUUID(), user, role, company);
        jdbc.update("INSERT INTO role_permission (id, role_id, permission_id) SELECT ?, ?, id FROM permission WHERE module = 'WORK_DIARY' AND action = ?",
                UUID.randomUUID(), role, action);
    }

    private UUID work(String name) {
        UUID customer = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO final_customer (id, company_id, customer_type, name, document) VALUES (?, ?, 'LEGAL', 'Cliente', ?)",
                customer, company, "%014d".formatted(Math.floorMod(customer.getLeastSignificantBits(), 100_000_000_000_000L)));
        jdbc.update("""
                INSERT INTO obra (id, company_id, final_customer_id, name, status, execution_location_type)
                VALUES (?, ?, ?, ?, 'ACTIVE', 'FINAL_CUSTOMER_LOCATION')
                """, id, company, customer, name);
        return id;
    }
}
