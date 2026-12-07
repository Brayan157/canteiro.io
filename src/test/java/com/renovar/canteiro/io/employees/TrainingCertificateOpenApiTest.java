package com.renovar.canteiro.io.employees;

import com.renovar.canteiro.io.config.OpenApiConfig;
import com.renovar.canteiro.io.employees.api.OccupationalExamAttachmentController;
import com.renovar.canteiro.io.employees.api.TrainingCertificateController;
import com.renovar.canteiro.io.employees.application.EmployeeComplianceAttachmentService;
import com.renovar.canteiro.io.shared.api.error.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = TrainingCertificateOpenApiTest.WebConfiguration.class)
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles({"aso-synthetic", "training-certificates", "occupational-exam-attachments"})
class TrainingCertificateOpenApiTest {
    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private EmployeeComplianceAttachmentService service;

    @Test
    void exportsThePrivatePdfContract() throws Exception {
        String openApi = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String base = "/api/v1/company/employees/{employeeId}/training-records/{recordId}/certificate";
        var paths = new ObjectMapper().readTree(openApi).path("paths");
        assertThat(paths.path(base).path("post").path("requestBody").path("content")
                .path("multipart/form-data").path("schema").path("required").get(0).asText()).isEqualTo("file");
        assertThat(paths.path(base).has("get")).isTrue();
        assertThat(paths.path(base + "/verification").has("post")).isTrue();
        assertThat(paths.path(base + "/download").path("get").path("responses").path("200").path("content")
                .path("application/pdf").path("schema").path("format").asText()).isEqualTo("binary");
        String exam = "/api/v1/company/employees/{employeeId}/occupational-exams/{recordId}/attachment";
        var examMultipart = paths.path(exam).path("post").path("requestBody").path("content").path("multipart/form-data");
        assertThat(examMultipart.path("schema").path("required").toString()).contains("file", "administrativeOnly");
        assertThat(paths.path(exam + "/verification").has("post")).isTrue();
        assertThat(paths.path(exam + "/download").has("get")).isTrue();
        String exportPath = System.getenv("TRAINING_CERTIFICATE_OPENAPI_EXPORT");
        if (exportPath != null && !exportPath.isBlank()) {
            Files.writeString(Path.of(exportPath), openApi);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(excludeName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
    @Import({TrainingCertificateController.class, OccupationalExamAttachmentController.class,
            GlobalExceptionHandler.class, OpenApiConfig.class})
    static class WebConfiguration { }
}
