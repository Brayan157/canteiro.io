package com.renovar.canteiro.io.platform.monitoring;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.PlatformUser;
import com.renovar.canteiro.io.identity.domain.PlatformUserRepository;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import java.time.Instant;
import java.util.UUID;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class MonitoringIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String URL = "/api/v1/platform/monitoring";
    @Autowired private MockMvc mvc;
    @Autowired private CompanyRepository companies;
    @Autowired private UserRepository users;
    @Autowired private PlatformUserRepository operators;
    @Autowired private CompanyUserRepository members;
    @Autowired private PasswordHasher passwords;

    @Test
    void ownerOnlyAggregates() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        for (int i = 0; i < 2; i++) {
            Company company = companies.save(Company.create("Synthetic Ltda.", "Synthetic",
                    Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()),
                    UUID.randomUUID() + "@example.org", null, null, null));
            UUID id = create(UserType.COMPANY);
            members.save(CompanyUser.create(id, company.getId()));
            mvc.perform(get(URL).with(jwt().jwt(token -> token.subject(id.toString()))))
                    .andExpect(status().isForbidden());
        }
        UUID support = create(UserType.PLATFORM);
        operators.save(PlatformUser.create(support, PlatformUserRole.PLATFORM_SUPPORT));
        mvc.perform(get(URL).with(jwt().jwt(token -> token.subject(support.toString()))))
                .andExpect(status().isForbidden());
        UUID owner = create(UserType.PLATFORM);
        operators.save(PlatformUser.create(owner, PlatformUserRole.PLATFORM_OWNER));
        // Monitoring reads are excluded from traffic. Exercise an ordinary API route first.
        mvc.perform(get("/api/v1/platform/companies").with(jwt().jwt(token -> token.subject(owner.toString()))))
                .andExpect(status().isOk());
        mvc.perform(get(URL).with(jwt().jwt(token -> token.subject(owner.toString()))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.database").value("UP"))
                .andExpect(jsonPath("$.business.companies", greaterThan(1)))
                .andExpect(jsonPath("$.databaseBytes").isNumber())
                .andExpect(jsonPath("$.backup").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.traffic.requests", greaterThan(0)))
                .andExpect(content().string(not(containsString("Synthetic"))))
                .andExpect(content().string(not(containsString("@example.org"))));
        mvc.perform(get("/v3/api-docs").with(jwt().jwt(token -> token.subject(owner.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/platform/monitoring'].get.responses['200']").exists())
                .andExpect(jsonPath("$.components.schemas.MonitoringResponse.properties.alerts").exists());
    }

    private UUID create(UserType type) {
        User user = User.create(UUID.randomUUID() + "@example.org", type);
        user.activate(passwords.hash("Aa1!" + UUID.randomUUID()), Instant.now());
        return users.save(user).getId();
    }
}
