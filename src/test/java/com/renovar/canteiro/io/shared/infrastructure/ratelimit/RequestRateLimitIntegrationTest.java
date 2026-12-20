package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "security.rate-limit.enabled=true",
        "security.rate-limit.origin-per-minute=8",
        "security.rate-limit.public-writes-per-10-minutes=2",
        "security.rate-limit.user-per-minute=5",
        "security.rate-limit.user-writes-per-minute=2",
        "security.rate-limit.user-heavy-per-minute=1"
})
class RequestRateLimitIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String FRONT = "http://localhost:5173";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void stopsALoggedUserAcrossAddressesWithoutAffectingAnotherUser() throws Exception {
        UUID robot = UUID.randomUUID();
        for (int i = 1; i <= 5; i++) assertNotEquals(429, statusOf(as(robot, get("/api/v1/auth/me")), "10.1.0." + i));
        perform(as(robot, get("/api/v1/auth/me")).header("Origin", FRONT), "10.1.0.9")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.detail").value("Muitas ações em pouco tempo. Aguarde 12 segundos e tente de novo."))
                .andExpect(header().string("Retry-After", "12"))
                .andExpect(header().string("Access-Control-Allow-Origin", FRONT))
                .andExpect(header().string("Access-Control-Expose-Headers", containsString("Retry-After")));
        assertNotEquals(429, statusOf(as(UUID.randomUUID(), get("/api/v1/auth/me")), "10.1.0.9"));
    }

    @Test
    void writesAndFilesHaveLowerLimitsThanReads() throws Exception {
        UUID writer = UUID.randomUUID();
        for (int i = 0; i < 2; i++) assertNotEquals(429, statusOf(as(writer, post("/api/v1/company/works")), "10.2.0.1"));
        assertEquals(429, statusOf(as(writer, post("/api/v1/company/works")), "10.2.0.1"));
        assertNotEquals(429, statusOf(as(writer, get("/api/v1/auth/me")), "10.2.0.1"));

        UUID exporter = UUID.randomUUID();
        String report = "/api/v1/company/cash-flow/report/pdf";
        assertNotEquals(429, statusOf(as(exporter, get(report)), "10.2.0.2"));
        assertEquals(429, statusOf(as(exporter, get(report)), "10.2.0.2"));
        assertNotEquals(429, statusOf(as(exporter, get("/api/v1/auth/me")), "10.2.0.2"));
    }

    @Test
    void anonymousAndInvalidTokenRequestsAreLimitedByOriginButPreflightIsFree() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertEquals(200, mockMvc.perform(options("/api/v1/auth/me").with(address("10.3.0.1")).header("Origin", FRONT)
                    .header("Access-Control-Request-Method", "GET")).andReturn().getResponse().getStatus());
        }
        for (int i = 0; i < 8; i++) {
            assertEquals(401, statusOf(get("/api/v1/auth/me").header("Authorization", "Bearer invalido"), "10.3.0.1"));
        }
        assertEquals(429, statusOf(get("/api/v1/auth/me").header("Authorization", "Bearer invalido"), "10.3.0.1"));
        assertEquals(401, statusOf(get("/api/v1/auth/me"), "10.3.0.2"));
    }

    @Test
    void publicFormsThatSendEmailHaveTheirOwnLimit() throws Exception {
        for (String path : new String[]{"/api/v1/onboarding/companies", "/api/v1/auth/password-reset/request"}) {
            assertNotEquals(429, statusOf(post(path).contentType("application/json").content("{}"), "10.4.0.1"));
        }
        assertEquals(429, statusOf(post("/api/v1/auth/activation/resend").contentType("application/json").content("{}"), "10.4.0.1"));
        assertNotEquals(429, statusOf(get("/api/v1/catalog"), "10.4.0.1"));
    }

    private static MockHttpServletRequestBuilder as(UUID user, MockHttpServletRequestBuilder request) {
        return request.with(jwt().jwt(token -> token.subject(user.toString())));
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String address) throws Exception {
        return mockMvc.perform(request.with(address(address)));
    }

    private int statusOf(MockHttpServletRequestBuilder request, String address) throws Exception {
        return perform(request, address).andReturn().getResponse().getStatus();
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor address(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }
}
