package com.renovar.canteiro.io.platform.company;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.access.application.InitialCompanyOwnerAccessProvisioner;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.governance.domain.AuditEventRepository;
import com.renovar.canteiro.io.identity.application.AccountActivationEmailSender;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.platform.catalog.domain.Plan;
import com.renovar.canteiro.io.platform.catalog.domain.PlanPrice;
import com.renovar.canteiro.io.platform.catalog.domain.PlanPriceRepository;
import com.renovar.canteiro.io.platform.catalog.domain.PlanRepository;
import com.renovar.canteiro.io.platform.company.domain.CompanyOnboardingPlanSelectionRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionItemRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@Import(CompanyOnboardingApiIntegrationTest.AccountActivationEmailTestConfiguration.class)
class CompanyOnboardingApiIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PlanRepository planRepository;

    @Autowired
    private PlanPriceRepository planPriceRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordHasher passwordHasher;

    @Autowired
    private CompanyUserRepository companyUserRepository;

    @Autowired
    private CompanyOnboardingPlanSelectionRepository selectionRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private SubscriptionRepository subscriptionRepository;

    @Autowired
    private SubscriptionItemRepository subscriptionItemRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private RolePermissionRepository rolePermissionRepository;

    @Autowired
    private UserRoleRepository userRoleRepository;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "Inicial,99.90,999.00", "Essencial,179.90,1799.00", "Profissional,299.90,2999.00",
            "Empresarial,449.90,4499.00", "Ilimitado,599.90,5999.00"
    })
    void exposesAndAcceptsTheAnnualCatalogPrice(String name, BigDecimal monthly, BigDecimal annual) throws Exception {
        String code = "YEAR_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Plan plan = planRepository.save(Plan.create(code, name, null));
        planPriceRepository.save(PlanPrice.create(plan.getId(), monthly, annual, LocalDate.now().minusDays(1), null));
        var catalog = mockMvc.perform(get("/api/v1/catalog")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var plans = new tools.jackson.databind.ObjectMapper().readTree(catalog).path("plans");
        var offer = plans.valueStream().filter(p -> code.equals(p.path("code").asText())).findFirst().orElseThrow();
        assertEquals(0, annual.compareTo(offer.path("annualAmount").decimalValue()));
        assertEquals(0, monthly.compareTo(offer.path("amount").decimalValue()));
        String payload = """
                {"corporateName":"Anual","document":"%s","email":"company-%s@example.com",
                 "ownerEmail":"owner-%s@example.com","planIds":["%s"],"billingPeriod":"ANNUAL","expectedAmount":%s}
                """.formatted(document(), UUID.randomUUID(), UUID.randomUUID(), plan.getId(), annual);
        mockMvc.perform(post("/api/v1/onboarding/companies").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.billingPeriod").value("ANNUAL"))
                .andExpect(jsonPath("$.quotedAmount").value(annual.intValue()));
    }

    @Test
    void requiresNewConfirmationWhenThePriceChangesBeforeOnboarding() throws Exception {
        Plan plan = planRepository.save(Plan.create("REVIEW_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(), "Review", null));
        planPriceRepository.save(PlanPrice.create(plan.getId(), new BigDecimal("149.90"), LocalDate.now().minusDays(1), null));
        String owner = "review-" + UUID.randomUUID() + "@example.com";
        String payload = """
                {"corporateName":"Revisão","document":"%s","email":"company-%s@example.com",
                 "ownerEmail":"%s","planIds":["%s"],"expectedAmount":%%s}
                """.formatted(document(), UUID.randomUUID(), owner, plan.getId());
        mockMvc.perform(post("/api/v1/onboarding/companies").contentType(MediaType.APPLICATION_JSON)
                        .content(payload.formatted("149.90").replace("\"planIds\"", "\"billingPeriod\":\"ANNUAL\",\"planIds\"")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ONBOARDING_PRICE_CHANGED"));
        mockMvc.perform(post("/api/v1/onboarding/companies").contentType(MediaType.APPLICATION_JSON)
                        .content(payload.formatted("139.90")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ONBOARDING_PRICE_CHANGED"));
        assertTrue(userRepository.findByEmail(owner).isEmpty());
        mockMvc.perform(post("/api/v1/onboarding/companies").contentType(MediaType.APPLICATION_JSON)
                        .content(payload.formatted("149.9")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.billingPeriod").value("MONTHLY"))
                .andExpect(jsonPath("$.quotedAmount").value(149.90));
    }

    @Test
    void createsCompanyWithAnInitialAdministratorRoleAfterSelectingAnActivePricedPlan() throws Exception {
        Plan plan = planRepository.save(Plan.create("ONBOARDING_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(), "Onboarding", null));
        planPriceRepository.save(PlanPrice.create(plan.getId(), new BigDecimal("149.90"), LocalDate.now().minusDays(1), null));
        String ownerEmail = "owner-" + UUID.randomUUID() + "@example.com";

        MvcResult result = mockMvc.perform(post("/api/v1/onboarding/companies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"corporateName":"Construtora Onboarding","document":"%s","email":"company-%s@example.com","ownerEmail":"%s","planIds":["%s"]}
                                """.formatted(document(), UUID.randomUUID(), ownerEmail, plan.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ownerEmail").value(ownerEmail))
                .andExpect(jsonPath("$.quotedAmount").value(149.90))
                .andExpect(jsonPath("$.selectedPlanIds[0]").value(plan.getId().toString()))
                .andReturn();

        String response = result.getResponse().getContentAsString();
        UUID companyId = UUID.fromString(response.replaceAll(".*\\\"companyId\\\":\\\"([^\\\"]+)\\\".*", "$1"));
        UUID ownerUserId = UUID.fromString(response.replaceAll(".*\\\"ownerUserId\\\":\\\"([^\\\"]+)\\\".*", "$1"));

        assertTrue(userRepository.findByEmail(ownerEmail).isPresent());
        assertTrue(companyUserRepository.findByUserIdAndCompanyId(ownerUserId, companyId).isPresent());
        assertEquals(1, selectionRepository.findByCompanyId(companyId).size());
        assertEquals(plan.getId(), selectionRepository.findByCompanyId(companyId).getFirst().getPlanId());
        var initialSubscription = subscriptionRepository.findByCompanyId(companyId).getFirst();
        assertEquals(SubscriptionStatus.PENDING_ACTIVATION, initialSubscription.getStatus());
        assertEquals(new BigDecimal("149.90"), initialSubscription.getQuotedAmount());
        assertEquals(LocalDate.now(java.time.ZoneOffset.UTC), initialSubscription.getPricingEffectiveDate());
        var subscriptionItem = subscriptionItemRepository.findBySubscriptionId(initialSubscription.getId()).getFirst();
        assertEquals(plan.getId(), subscriptionItem.getPlanId());
        assertEquals(plan.getCode(), subscriptionItem.getPlanCode());
        assertEquals(plan.getName(), subscriptionItem.getPlanName());
        Role initialRole = roleRepository.findByCompanyId(companyId, Pageable.unpaged()).stream()
                .filter(role -> InitialCompanyOwnerAccessProvisioner.ROLE_NAME.equals(role.getName()))
                .findFirst()
                .orElseThrow();
        UserRole ownerRole = userRoleRepository.findByUserIdAndRoleIdAndCompanyId(
                ownerUserId, initialRole.getId(), companyId
        ).orElseThrow();
        Set<UUID> activePermissionIds = permissionRepository.findAll(Pageable.unpaged()).stream()
                .filter(permission -> permission.isActive())
                .map(permission -> permission.getId())
                .collect(java.util.stream.Collectors.toSet());
        List<String> activePermissionCodes = permissionRepository.findAll(Pageable.unpaged()).stream()
                .filter(permission -> permission.isActive())
                .map(permission -> permission.code())
                .sorted()
                .toList();
        Set<UUID> initialRolePermissionIds = rolePermissionRepository.findByRoleId(initialRole.getId()).stream()
                .filter(RolePermission::isActive)
                .map(RolePermission::getPermissionId)
                .collect(java.util.stream.Collectors.toSet());

        assertTrue(ownerRole.isActive());
        assertEquals(activePermissionIds, initialRolePermissionIds);
        var onboardingAuditEvent = auditEventRepository.findByCompanyId(companyId, Pageable.unpaged()).stream()
                .filter(event -> event.getEntityId().equals(companyId) && event.getActorUserId().equals(ownerUserId))
                .findFirst()
                .orElseThrow();
        assertEquals(initialRole.getId().toString(), onboardingAuditEvent.getAfterData().values()
                .get("initialOwnerRoleId"));
        assertEquals(InitialCompanyOwnerAccessProvisioner.ROLE_NAME, onboardingAuditEvent.getAfterData().values()
                .get("initialOwnerRoleName"));
        assertEquals(activePermissionCodes, onboardingAuditEvent.getAfterData().values()
                .get("initialOwnerPermissionCodes"));

        User owner = userRepository.findById(ownerUserId).orElseThrow();
        owner.activate(passwordHasher.hash("CompanyOwner#2026"), Instant.now());
        userRepository.save(owner);
        mockMvc.perform(get("/api/v1/auth/me")
                        .with(jwt().jwt(token -> token.subject(ownerUserId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.permissions", org.hamcrest.Matchers.containsInAnyOrder(
                        activePermissionCodes.toArray(String[]::new))));
        mockMvc.perform(get("/api/v1/company/workforce/employments")
                        .param("employeeId", UUID.randomUUID().toString())
                        .with(jwt().jwt(token -> token.subject(ownerUserId.toString()))))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/company/access/change-authorizations/{module}/{operation}",
                        AccessModule.CUSTOMERS, "CREATE")
                        .with(jwt().jwt(token -> token.subject(ownerUserId.toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("DIRECT"));
    }

    @Test
    void rejectsOnboardingWithoutAPlanBeforeCreatingTheOwnerUser() throws Exception {
        String ownerEmail = "missing-plan-" + UUID.randomUUID() + "@example.com";

        mockMvc.perform(post("/api/v1/onboarding/companies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"corporateName":"Construtora Sem Plano","document":"%s","email":"company-%s@example.com","ownerEmail":"%s","planIds":[]}
                                """.formatted(document(), UUID.randomUUID(), ownerEmail)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertTrue(userRepository.findByEmail(ownerEmail).isEmpty());
    }

    @Test
    void keepsCompanyUsersOutOfPlatformRoutesWithAProblemResponse() throws Exception {
        Plan plan = planRepository.save(Plan.create("ONBOARDING_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(), "Onboarding", null));
        planPriceRepository.save(PlanPrice.create(plan.getId(), new BigDecimal("99.90"), LocalDate.now().minusDays(1), null));
        String ownerEmail = "owner-" + UUID.randomUUID() + "@example.com";
        String response = mockMvc.perform(post("/api/v1/onboarding/companies")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"corporateName":"Construtora Rotas","document":"%s","email":"company-%s@example.com","ownerEmail":"%s","planIds":["%s"]}
                                """.formatted(document(), UUID.randomUUID(), ownerEmail, plan.getId())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID ownerUserId = UUID.fromString(response.replaceAll(".*\\\"ownerUserId\\\":\\\"([^\\\"]+)\\\".*", "$1"));
        User owner = userRepository.findById(ownerUserId).orElseThrow();
        owner.activate(passwordHasher.hash("CompanyOwner#2026"), Instant.now());
        userRepository.save(owner);

        mockMvc.perform(get("/api/v1/platform/companies")
                        .with(jwt().jwt(token -> token.subject(ownerUserId.toString()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    @Test
    void reportsClientMistakesWithClientErrorStatuses() throws Exception {
        mockMvc.perform(get("/api/v1/onboarding/companies/does-not-exist/anywhere"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/catalog"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mockMvc.perform(post("/api/v1/onboarding/companies").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void sendsBrowserHardeningHeadersOnApiResponses() throws Exception {
        mockMvc.perform(get("/api/v1/catalog"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
    }

    private String document() {
        return "DOC-" + UUID.randomUUID().toString().substring(0, 14);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AccountActivationEmailTestConfiguration {

        @Bean
        @Primary
        AccountActivationEmailSender accountActivationEmailSender() {
            return (email, rawActivationToken, expiresAt) -> { };
        }
    }
}
