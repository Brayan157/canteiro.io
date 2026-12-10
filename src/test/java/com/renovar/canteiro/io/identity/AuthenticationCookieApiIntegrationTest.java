package com.renovar.canteiro.io.identity;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class AuthenticationCookieApiIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final String PASSWORD = "Canteiro#2026Seguro";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordHasher passwordHasher;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void remembersAccessInHttpOnlyCookieAndRotatesItWithoutReturningRefreshToken() throws Exception {
        createActiveUser("remember-cookie@example.com");

        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "remember-cookie@example.com",
                                  "password": "Canteiro#2026Seguro",
                                  "rememberAccess": true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn();

        Cookie firstCookie = requireRefreshCookie(login);
        assertTrue(firstCookie.isHttpOnly());
        assertFalse(firstCookie.getSecure());
        assertEquals(30 * 24 * 60 * 60, firstCookie.getMaxAge());
        assertTrue(login.getResponse().getHeader("Set-Cookie").contains("SameSite=Strict"));

        MvcResult refresh = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(firstCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn();

        Cookie rotatedCookie = requireRefreshCookie(refresh);
        assertNotEquals(firstCookie.getValue(), rotatedCookie.getValue());
        assertEquals(firstCookie.getMaxAge(), rotatedCookie.getMaxAge());

        // Access tokens da mesma sessão continuam válidos após a renovação e caem juntos no logout.
        String firstAccess = com.jayway.jsonpath.JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        String rotatedAccess = com.jayway.jsonpath.JsonPath.read(refresh.getResponse().getContentAsString(), "$.accessToken");
        for (String access : java.util.List.of(firstAccess, rotatedAccess)) {
            jwtDecoder.decode(access);
        }

        MvcResult logout = mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(rotatedCookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNoContent())
                .andReturn();

        assertEquals(0, requireRefreshCookie(logout).getMaxAge());
        for (String access : java.util.List.of(firstAccess, rotatedAccess)) {
            org.junit.jupiter.api.Assertions.assertThrows(org.springframework.security.oauth2.jwt.JwtValidationException.class, () -> jwtDecoder.decode(access));
        }

        mockMvc.perform(post("/api/v1/auth/refresh").cookie(rotatedCookie)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        for (var request : java.util.List.of(post("/api/v1/auth/logout").cookie(rotatedCookie), post("/api/v1/auth/logout"))) {
            MvcResult repeated = mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isNoContent()).andReturn();
            assertEquals(0, requireRefreshCookie(repeated).getMaxAge());
            assertEquals(rotatedCookie.getPath(), requireRefreshCookie(repeated).getPath());
        }
    }

    @Test
    void locksNormalizedIdentityPerOriginAndResetsFailuresOnSuccess() throws Exception {
        String email = "throttle-account@example.test";
        String attacker = "192.0.2.20";
        createActiveUser(email);
        var tasks = IntStream.range(0, 6).mapToObj(n -> (Callable<Integer>) () ->
                attempt(n % 2 == 0 ? email : email.toUpperCase(java.util.Locale.ROOT),
                        "Wrong-password", attacker).getResponse().getStatus()).toList();
        try (var workers = Executors.newFixedThreadPool(6)) {
            var outcomes = workers.invokeAll(tasks);
            var statuses = new java.util.ArrayList<Integer>();
            for (var outcome : outcomes) {
                statuses.add(outcome.get());
            }
            assertEquals(5, java.util.Collections.frequency(statuses, 401));
            assertEquals(1, java.util.Collections.frequency(statuses, 429));
        }
        assertLimited(attempt(email, PASSWORD, attacker), 60);
        // Quem erra a senha a partir de outro IP não trava o dono legítimo.
        assertEquals(200, attempt(email, PASSWORD, "203.0.113.7").getResponse().getStatus());
        unlock(email, attacker);
        assertEquals(401, attempt(email, "Wrong-password", attacker).getResponse().getStatus());
        assertLimited(attempt(email, PASSWORD, attacker), 300);
        unlock(email, attacker);
        assertEquals(401, attempt(email, "Wrong-password", attacker).getResponse().getStatus());
        assertLimited(attempt(email, PASSWORD, attacker), 900);
        unlock(email, attacker);
        assertEquals(200, attempt(email, PASSWORD, attacker).getResponse().getStatus());
        for (int i = 0; i < 5; i++) {
            assertEquals(401, attempt(email, "Wrong-password", attacker).getResponse().getStatus());
        }
        assertLimited(attempt(email, PASSWORD, attacker), 60);
    }


    @Test
    void appliesTheSameLimitsToUnknownAccountsAndIgnoresClientForwardingHeaders() throws Exception {
        String email = "missing-account@example.test";
        String origin = "198.51.100.1";
        for (int i = 0; i < 5; i++) {
            var response = attempt(email, "Wrong-password", origin).getResponse();
            assertEquals(401, response.getStatus());
            assertTrue(response.getContentAsString().contains("E-mail ou senha incorretos."));
        }
        for (int i = 5; i < 30; i++) {
            assertLimited(attempt(email, "Wrong-password", origin), 60);
        }
        assertLimited(attempt("different-account@example.test", "Wrong-password", origin), 60);
        assertEquals(401, attempt("different-account@example.test", "Wrong-password", "198.51.100.2")
                .getResponse().getStatus());
    }

    private void unlock(String email, String origin) {
        jdbc.sql("""
                UPDATE login_attempt_limit SET blocked_until = CURRENT_TIMESTAMP - INTERVAL '1 second'
                WHERE scope = 'ACCOUNT' AND subject_hash = encode(digest(:email, 'sha256'), 'hex')
                """).param("email", email + "|" + origin).update();
    }

    private void assertLimited(MvcResult result, long maximumDelay) throws Exception {
        var response = result.getResponse();
        assertEquals(429, response.getStatus());
        long retry = Long.parseLong(response.getHeader("Retry-After"));
        assertTrue(retry > 0 && retry <= maximumDelay);
        assertTrue(response.getContentAsString().contains("LOGIN_RATE_LIMITED"));
        assertFalse(response.getContentAsString().contains("@example.test"));
    }

    private MvcResult attempt(String email, String password, String origin) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","rememberAccess":false}
                                """.formatted(email, password))
                        .header("Origin", "http://localhost:5173")
                        .header("X-Forwarded-For", java.util.UUID.randomUUID().toString())
                        .with(request -> {
                            request.setRemoteAddr(origin);
                            return request;
                        }))
                .andExpect(header().string("Access-Control-Expose-Headers",
                        org.hamcrest.Matchers.containsString("Retry-After")))
                .andReturn();
    }

    @Test
    void usesSessionCookieWhenRememberAccessIsFalse() throws Exception {
        createActiveUser("session-cookie@example.com");

        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "session-cookie@example.com",
                                  "password": "Canteiro#2026Seguro",
                                  "rememberAccess": false
                                }
                                """))
                .andExpect(status().isOk())
                .andReturn();

        assertEquals(-1, requireRefreshCookie(login).getMaxAge());
    }

    @Test
    void rememberAccessIsOptionalAndDefaultsToSessionCookie() throws Exception {
        createActiveUser("optional-remember@example.com");
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"optional-remember@example.com\",\"password\":\"Canteiro#2026Seguro\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertEquals(-1, requireRefreshCookie(login).getMaxAge());
    }

    private Cookie requireRefreshCookie(MvcResult result) {
        Cookie cookie = result.getResponse().getCookie("canteiro_refresh");
        assertNotNull(cookie);
        return cookie;
    }

    private void createActiveUser(String email) {
        User user = User.create(email, UserType.COMPANY);
        user.activate(passwordHasher.hash(PASSWORD), Instant.now());
        userRepository.save(user);
    }
}
