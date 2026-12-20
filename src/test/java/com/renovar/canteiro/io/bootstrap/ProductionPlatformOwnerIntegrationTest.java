package com.renovar.canteiro.io.bootstrap;

import com.renovar.canteiro.io.identity.application.AccountActivationEmailSender;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserStatus;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import com.renovar.canteiro.io.PostgresTestDatabase;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ActiveProfiles(value = {"prod", "test"}, inheritProfiles = false)
@TestPropertySource(properties = {"bootstrap.owner.enabled=true", "bootstrap.owner.email=owner@example.test",
        "storage.provider=local", "springdoc.api-docs.enabled=true", "security.api-docs.public=true",
        "security.mfa.encryption-key=YWJjZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXowMTIzNDU="})
@AutoConfigureMockMvc(printOnlyOnFailure = false, print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
@SpringBootTest
@Testcontainers
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProductionPlatformOwnerIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = PostgresTestDatabase.create()
            .waitingFor(Wait.forSuccessfulCommand("pg_isready -h 127.0.0.1 -U test -d test"));

    @MockitoBean AccountActivationEmailSender mail;
    @Autowired ProductionPlatformOwnerBootstrap bootstrap;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository users;
    @Autowired MockMvc mvc;

    @Test
    @Order(1)
    @DirtiesContext
    void ownerActivatesOnceAndPublishesPricedPlanWithRealSession() throws Exception {
        var pending = users.findByEmail("owner@example.test").orElseThrow();
        assertThat(pending.getStatus()).isEqualTo(UserStatus.PENDING_ACTIVATION);
        assertThat(pending.getPasswordHash()).isNull();
        bootstrap.run(null);
        var token = ArgumentCaptor.forClass(String.class);
        verify(mail).send(eq(pending.getEmail()), token.capture(), any());
        mvc.perform(get("/api/v1/catalog")).andExpect(status().isOk()).andExpect(jsonPath("$.plans").isEmpty());
        mvc.perform(post("/api/v1/auth/activate").contentType(APPLICATION_JSON)
                .content("""
                        {"activationToken":"%s","password":"Synthetic#Only2026"}
                        """.formatted(token.getValue()))).andExpect(status().isNoContent());
        bootstrap.run(null);
        verifyNoMoreInteractions(mail);
        assertThat(jdbc.queryForObject("select count(*) from platform_user", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("""
                select count(*) from audit_event where actor_type='SYSTEM' and company_id is null
                and entity_id=? and metadata->>'origin'='production-owner-bootstrap' and action='CREATE'
                """, Integer.class, pending.getId())).isOne();

        var json = new ObjectMapper();
        String bearer = login();
        String plans = "/api/v1/platform/catalog/plans";
        var plan = mvc.perform(post(plans).header("Authorization", bearer).contentType(APPLICATION_JSON)
                .content("""
                        {"code":"SYNTHETIC","name":"Synthetic"}
                        """)).andExpect(status().isCreated()).andReturn();
        String id = json.readTree(plan.getResponse().getContentAsString()).path("id").asString();
        mvc.perform(post(plans + "/" + id + "/prices").header("Authorization", bearer).contentType(APPLICATION_JSON)
                .content("""
                        {"amount":"12.34","validFrom":"2020-01-01"}
                        """)).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/catalog")).andExpect(status().isOk())
                .andExpect(jsonPath("$.plans[0].code").value("SYNTHETIC"))
                .andExpect(jsonPath("$.plans[0].amount").value(12.34));
    }

    @Test
    @Order(2)
    void restartRetainsOwnerAndCatalogWithoutNewInvitation() throws Exception {
        verifyNoMoreInteractions(mail);
        assertThat(jdbc.queryForObject("select count(*) from platform_user", Integer.class)).isOne();
        mvc.perform(get("/api/v1/platform/catalog/plans").header("Authorization", login()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/catalog")).andExpect(status().isOk())
                .andExpect(jsonPath("$.plans[0].code").value("SYNTHETIC"))
                .andExpect(jsonPath("$.plans[0].amount").value(12.34));
    }

    private static String recovery;
    private static String spare;
    private static String firstCode;

    private String login() throws Exception {
        var challenge = challenge();
        var mapper = new ObjectMapper();
        String token = challenge.path("challengeToken").asString();
        String code;
        if (challenge.path("step").asString().equals("SETUP")) {
            assertThat(jdbc.queryForObject("select count(*) from refresh_token", Integer.class)).isZero();
            assertThat(challenge.path("recoveryCodes").size()).isEqualTo(8);
            recovery = challenge.path("recoveryCodes").get(0).asString();
            spare = challenge.path("recoveryCodes").get(1).asString();
            submit(token, recovery).andExpect(status().isUnauthorized());
            code = totp(challenge.path("secret").asString());
            firstCode = code;
        } else {
            assertThat(challenge.has("secret")).isFalse();
            assertThat(challenge.has("recoveryCodes")).isFalse();
            submit(token, firstCode).andExpect(status().isUnauthorized());
            code = recovery;
        }
        var result = submit(token, code).andExpect(status().isOk()).andReturn();
        submit(token, code).andExpect(status().isUnauthorized());
        return "Bearer " + mapper.readTree(result.getResponse().getContentAsString()).path("accessToken").asString();
    }

    @Test
    @Order(3)
    void verifiesRecoveryExpiryReplacementAndLimits() throws Exception {
        String old = challenge().path("challengeToken").asString();
        String current = challenge().path("challengeToken").asString();
        submit(old, spare).andExpect(status().isUnauthorized());
        submit(current, recovery).andExpect(status().isUnauthorized());
        jdbc.update("update platform_owner_mfa set expires_at=current_timestamp - interval '5 minutes'");
        submit(current, spare).andExpect(status().isUnauthorized());
        String fresh = challenge().path("challengeToken").asString();
        submit(fresh, spare).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from platform_owner_recovery", Integer.class)).isEqualTo(6);
        String limited = challenge().path("challengeToken").asString();
        for (int i = 0; i < 5; i++) submit(limited, "invalid").andExpect(status().isUnauthorized());
        submit(limited, "invalid").andExpect(status().isTooManyRequests());
    }

    @Test
    @Order(4)
    void exportsOpenApi() throws Exception {
        var result = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn();
        var body = result.getResponse().getContentAsString();
        var paths = new ObjectMapper().readTree(body).path("paths");
        assertThat(paths.path("/api/v1/auth/login").path("post").path("responses").has("202")).isTrue();
        var verifyResponses = paths.path("/api/v1/auth/mfa/verify").path("post").path("responses");
        assertThat(verifyResponses.path("200").path("content").has("application/json")).isTrue();
        assertThat(verifyResponses.path("429").path("content").has("application/problem+json")).isTrue();
        if (System.getenv("MFA_EXPORT") != null) {
            java.nio.file.Files.writeString(java.nio.file.Path.of("build/mfa-api/openapi-mfa.json"), body);
        }
    }

    private org.springframework.test.web.servlet.ResultActions submit(String token, String code) throws Exception {
        return mvc.perform(post("/api/v1/auth/mfa/verify").contentType(APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsString(java.util.Map.of("challengeToken", token, "code", code))));
    }

    private String totp(String base32) throws Exception {
        var key = new java.math.BigInteger("0");
        for (char c : base32.toCharArray()) {
            key = key.shiftLeft(5).add(java.math.BigInteger.valueOf("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c)));
        }
        var raw = new byte[20];
        for (int i = 19; i >= 0; i--) {
            raw[i] = key.byteValue();
            key = key.shiftRight(8);
        }
        var mac = javax.crypto.Mac.getInstance("HmacSHA1");
        mac.init(new javax.crypto.spec.SecretKeySpec(raw, "HmacSHA1"));
        var digest = mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(java.time.Instant.now().getEpochSecond()/30).array());
        int decimal = java.nio.ByteBuffer.wrap(digest).getInt(digest[19] & 15) & Integer.MAX_VALUE;
        return "%06d".formatted(decimal % 1000000);
    }

    private tools.jackson.databind.JsonNode challenge() throws Exception {
        var login = mvc.perform(post("/api/v1/auth/login").contentType(APPLICATION_JSON)
                .content("""
                        {"email":"owner@example.test","password":"Synthetic#Only2026"}
                        """)).andExpect(status().isAccepted()).andExpect(jsonPath("$.accessToken").doesNotExist()).andReturn();
        assertThat(login.getResponse().getHeader("Set-Cookie")).isNull();
        assertThat(login.getResponse().getHeader("Cache-Control")).contains("no-store");
        return new ObjectMapper().readTree(login.getResponse().getContentAsString());
    }
}
