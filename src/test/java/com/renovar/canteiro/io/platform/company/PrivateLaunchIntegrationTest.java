package com.renovar.canteiro.io.platform.company;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@TestPropertySource(properties = "commercial.signup.enabled=false")
class PrivateLaunchIntegrationTest extends AbstractPostgresIntegrationTest {
    @Autowired
    private MockMvc mvc;

    @Test
    void closedSignupRejectsPublicCompanyAndAnonymousCourtesyButKeepsCatalog() throws Exception {
        String body = """
                {"corporateName":"Teste", "document":"12345678901234","email":"empresa@example.org",
                 "ownerEmail":"dono@example.org","planIds":["00000000-0000-0000-0000-000000000001"]}
                """;
        mvc.perform(post("/api/v1/onboarding/companies").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/companies/courtesy").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/catalog")).andExpect(status().isOk());
    }
}
