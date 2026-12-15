package com.renovar.canteiro.io.platform.subscription;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.application.CompanySubscriptionAccessService;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayBillingMethod;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionDunningService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionTerminationService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionTrialService;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import org.junit.jupiter.api.Test;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class SubscriptionTerminationIntegrationTest extends AbstractPostgresIntegrationTest {
    @Autowired CompanyRepository companies;
    @Autowired SubscriptionRepository subscriptions;
    @Autowired UserRepository users;
    @Autowired CompanyUserRepository memberships;
    @Autowired SubscriptionBillingRepository billing;
    @Autowired CompanySubscriptionAccessService access;
    @Autowired SubscriptionTerminationService termination;
    @Autowired PlatformChargeRepository charges;
    @Autowired SubscriptionDunningService dunning;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;
    @Autowired SubscriptionTrialService trials;
    @Autowired MockMvc mockMvc;
    @Autowired PasswordHasher passwordHasher;

    record Customer(UUID company, UUID subscription, UUID user) {}

    @Test
    void scheduledCancellationImmediatelyStopsRenewalButNotAccessAndRetainsDebt() {
        var customer = customer();
        LocalDate today = LocalDate.now(clock);
        cancel(customer, today.plusDays(1));
        assertEquals(SubscriptionAccessLevel.FULL, access.resolveAccessLevel(customer.company()));
        assertFalse(billing.hasEnded(customer.company(), today));
        assertTrue(billing.hasEnded(customer.company(), today.plusDays(1)));
        assertTrue(billing.billableSubscriptions().stream().noneMatch(s -> s.id().equals(customer.subscription())));
        assertTrue(transactions.execute(tx -> billing.lockBillable(customer.company(), customer.subscription())).isEmpty());
        termination.processDue();
        assertEquals(0, events(customer));

        charge(customer, today.minusDays(12));
        assertEquals(SubscriptionAccessLevel.BLOCKED, access.resolveAccessLevel(customer.company()));
        assertTrue(billing.latestChargeDueDate(customer.subscription()).isEmpty());
    }

    @Test
    void latePaymentCannotRestoreAccessEvenBeforeJobAndTerminationIsAuditedOnce() {
        var customer = customer();
        var other = customer();
        LocalDate today = LocalDate.now(clock);
        var unpaid = charge(customer, today.minusDays(14));
        dunning.evaluateCompany(customer.company());
        cancel(customer, today);
        var charge = charges.findById(unpaid.getId()).orElseThrow();
        charge.applyGatewayStatus(PlatformChargeStatus.CONFIRMED, clock.instant());
        charges.save(charge);
        dunning.evaluateCompany(customer.company());
        assertEquals(PlatformChargeStatus.CONFIRMED, charges.findById(charge.getId()).orElseThrow().getStatus());
        assertEquals(SubscriptionAccessLevel.ENDED_READ_ONLY, access.resolveAccessLevel(customer.company()));
        assertEquals(LocalDate.now(clock).plusDays(90), access.resolveAccess(customer.company()).dataDeletionOn());
        assertEquals(0, events(customer));
        assertEquals(0, termination.processDue().failed());
        assertEquals(0, termination.processDue().failed());
        assertEquals(1, events(customer));
        assertEquals(SubscriptionAccessLevel.ENDED_READ_ONLY, access.resolveAccessLevel(customer.company()));
        assertEquals(SubscriptionAccessLevel.FULL, access.resolveAccessLevel(other.company()));
        assertEquals(0, events(other));
    }

    @Test
    void cycleRechecksCurrentPriceAndTenantInsideTheLock() {
        var customer = customer();
        var candidate = billing.billableSubscriptions().stream().filter(s -> s.id().equals(customer.subscription()))
                .findFirst().orElseThrow();
        assertEquals(new BigDecimal("99.90"), candidate.quotedAmount());
        var plan = UUID.randomUUID();
        jdbc.update("insert into plan(id,code,name) values(?,?,?)", plan,
                "P" + plan.toString().replace("-", "").toUpperCase(), "Equipe");
        var today = LocalDate.now(clock);
        jdbc.update("""
                insert into subscription_service_request(id,subscription_id,company_id,requested_by,requested_at,
                    request_type,period_start,period_end_exclusive,effective_on,plan_id,offer_name,
                    plan_names,plan_ids,feature_ids,previous_amount,monthly_amount,prorated_amount)
                values(?,?,?,?,now(),'CHANGE_PLAN',?,?,?,?,'Equipe','{Equipe}',array[?]::uuid[],'{}',99.90,149.90,0)
                """, UUID.randomUUID(), customer.subscription(), customer.company(), customer.user(), today,
                today.plusMonths(1), today, plan, plan);
        var updated = transactions.execute(tx -> billing.lockBillable(candidate.companyId(), candidate.id())).orElseThrow();
        assertEquals(new BigDecimal("149.90"), updated.quotedAmount());
        var overview = billing.currentSubscription(customer.company()).orElseThrow();
        assertEquals(updated.quotedAmount(), overview.quotedAmount());
        assertEquals("Equipe", overview.plans().getFirst());
        assertTrue(transactions.execute(tx -> billing.lockBillable(UUID.randomUUID(), candidate.id())).isEmpty());
        cancel(customer, today.plusMonths(1));
        assertTrue(transactions.execute(tx -> billing.lockBillable(candidate.companyId(), candidate.id())).isEmpty());
    }

    private int events(Customer customer) {
        return jdbc.queryForObject("""
                select count(*) from audit_event where company_id=? and actor_type='SYSTEM'
                and entity_type='SubscriptionTermination'
                """, Integer.class, customer.company());
    }

    @Test
    void expiredTrialsAdvanceWithoutGatewayButCancelledTrialsAreNeverBilled() {
        var ending = customer(true);
        var renewing = customer(true);
        cancel(ending, LocalDate.now(clock));
        trials.advanceExpiredTrials();
        trials.advanceExpiredTrials();
        termination.processDue();
        assertEquals(SubscriptionStatus.AWAITING_PAYMENT,
                subscriptions.findById(renewing.subscription()).orElseThrow().getStatus());
        assertEquals(SubscriptionStatus.TRIAL, subscriptions.findById(ending.subscription()).orElseThrow().getStatus());
        assertEquals(1, events(ending));
        assertEquals(SubscriptionAccessLevel.ENDED_READ_ONLY, access.resolveAccessLevel(ending.company()));
        assertTrue(billing.billableSubscriptions().stream().noneMatch(s -> s.id().equals(ending.subscription())));
        assertTrue(billing.billableSubscriptions().stream().anyMatch(s -> s.id().equals(renewing.subscription())));
        assertEquals(1, jdbc.queryForObject("""
                select count(*) from audit_event where company_id=? and actor_type='SYSTEM' and entity_type='Subscription'
                """, Integer.class, renewing.company()));
    }

    @Test
    void endedCompanyReadsItsDataUntilTheDeletionDateButCannotWrite() throws Exception {
        var customer = customer();
        LocalDate today = LocalDate.now(clock);
        cancel(customer, today.minusDays(10));
        var user = users.findById(customer.user()).orElseThrow();
        user.activate(passwordHasher.hash("Canteiro#2026Seguro"), Instant.now());
        users.save(user);

        mockMvc.perform(get("/api/v1/auth/me").with(jwt().jwt(token -> token.subject(customer.user().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.access.level").value("ENDED_READ_ONLY"))
                .andExpect(jsonPath("$.access.dataDeletionOn").value(today.plusDays(80).toString()));
        mockMvc.perform(post("/api/v1/company/customers").contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(jwt().jwt(token -> token.subject(customer.user().toString()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value(containsString("assinatura foi encerrada")));

        var expired = customer();
        cancel(expired, today.minusDays(90));
        assertEquals(SubscriptionAccessLevel.BLOCKED, access.resolveAccessLevel(expired.company()));
    }

    private Customer customer() {
        return customer(false);
    }

    private Customer customer(boolean trial) {
        var company = companies.save(Company.create("Empresa teste", null, UUID.randomUUID().toString().substring(0, 14),
                UUID.randomUUID() + "@example.invalid", null, null, null));
        var today = LocalDate.now(clock);
        var subscription = Subscription.create(company.getId(), new CatalogPriceQuote(Set.of(UUID.randomUUID()),
                new BigDecimal("99.90"), today.minusDays(30), CatalogPricingSource.INDIVIDUAL_PLANS, null));
        subscription.startTrial(today.minusDays(30));
        if (!trial) subscription.advanceTrial(today);
        var saved = subscriptions.save(subscription);
        var user = users.save(User.create(UUID.randomUUID() + "@example.invalid", UserType.COMPANY));
        memberships.save(CompanyUser.create(user.getId(), company.getId()));
        return new Customer(company.getId(), saved.getId(), user.getId());
    }

    private void cancel(Customer customer, LocalDate end) {
        jdbc.update("""
                insert into subscription_service_request(id,subscription_id,company_id,requested_by,requested_at,
                    request_type,period_start,period_end_exclusive,effective_on,plan_names,plan_ids,feature_ids,
                    previous_amount,prorated_amount)
                values(?,?,?,?,now(),'CANCEL',?,?,?,'{}','{}','{}',99.90,0)
                """, UUID.randomUUID(), customer.subscription(), customer.company(), customer.user(),
                end.minusMonths(1), end, end);
    }

    private PlatformCharge charge(Customer customer, LocalDate due) {
        return charges.save(PlatformCharge.create(customer.company(), customer.subscription(),
                new PaymentGatewayProviderCode("TEST_END"), "subscription-upgrade-" + UUID.randomUUID(),
                "cus_" + customer.company(), "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX,
                new BigDecimal("10.00"), due, PlatformChargeStatus.PENDING));
    }
}
