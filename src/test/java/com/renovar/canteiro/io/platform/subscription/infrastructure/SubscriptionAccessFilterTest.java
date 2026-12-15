package com.renovar.canteiro.io.platform.subscription.infrastructure;

import com.renovar.canteiro.io.platform.subscription.application.CompanySubscriptionAccessService;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SubscriptionAccessFilterTest {

    @Test
    void ignoresOnboardingRoutesWithoutResolvingTheCompanyAccess() throws Exception {
        TenantContextHolder tenantContextHolder = mock(TenantContextHolder.class);
        CompanySubscriptionAccessService accessService = mock(CompanySubscriptionAccessService.class);
        SubscriptionAccessFilter filter = new SubscriptionAccessFilter(
                tenantContextHolder, accessService, mock(tools.jackson.databind.ObjectMapper.class)
        );
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/onboarding/companies");
        AtomicBoolean endpointReached = new AtomicBoolean(false);

        filter.doFilter(request, new MockHttpServletResponse(), (ignoredRequest, ignoredResponse) -> endpointReached.set(true));

        assertTrue(endpointReached.get());
        verify(tenantContextHolder, never()).requireCurrentTenant();
        verify(accessService, never()).resolveAccessLevel(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void blocksTheExactCompanyRootRouteWhenSubscriptionAccessIsBlocked() throws Exception {
        UUID companyId = UUID.randomUUID();
        TenantContextHolder tenantContextHolder = mock(TenantContextHolder.class);
        CompanySubscriptionAccessService accessService = mock(CompanySubscriptionAccessService.class);
        when(tenantContextHolder.currentTenant()).thenReturn(Optional.of(new TenantContext(UUID.randomUUID(), companyId)));
        when(accessService.resolveAccessLevel(companyId)).thenReturn(SubscriptionAccessLevel.BLOCKED);
        SubscriptionAccessFilter filter = new SubscriptionAccessFilter(
                tenantContextHolder, accessService, mock(tools.jackson.databind.ObjectMapper.class)
        );
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/company");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (ignoredRequest, ignoredResponse) -> {
            throw new AssertionError("A blocked company request must not reach the endpoint");
        });

        assertEquals(403, response.getStatus());
        verify(accessService).resolveAccessLevel(companyId);
    }

    @ParameterizedTest
    @EnumSource(value = SubscriptionAccessLevel.class, names = {"READ_ONLY", "DELINQUENT_READ_ONLY", "ENDED_READ_ONLY"})
    void permitsReadsAndRejectsWritesWhenCompanyIsReadOnly(SubscriptionAccessLevel level) throws Exception {
        UUID companyId = UUID.randomUUID();
        TenantContextHolder tenantContextHolder = mock(TenantContextHolder.class);
        CompanySubscriptionAccessService accessService = mock(CompanySubscriptionAccessService.class);
        when(tenantContextHolder.currentTenant()).thenReturn(Optional.of(new TenantContext(UUID.randomUUID(), companyId)));
        when(accessService.resolveAccessLevel(companyId)).thenReturn(level);
        SubscriptionAccessFilter filter = new SubscriptionAccessFilter(
                tenantContextHolder, accessService, mock(tools.jackson.databind.ObjectMapper.class)
        );
        AtomicBoolean readReachedEndpoint = new AtomicBoolean(false);

        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/company/access/permissions"),
                new MockHttpServletResponse(),
                (ignoredRequest, ignoredResponse) -> readReachedEndpoint.set(true)
        );
        MockHttpServletResponse writeResponse = new MockHttpServletResponse();
        filter.doFilter(
                new MockHttpServletRequest("POST", "/api/v1/company/access/roles"),
                writeResponse,
                (ignoredRequest, ignoredResponse) -> {
                    throw new AssertionError("A read-only write must not reach the endpoint");
                }
        );

        assertTrue(readReachedEndpoint.get());
        assertEquals(403, writeResponse.getStatus());
    }

    @Test
    void doesNotTreatRoutesWithOnlyASimilarPrefixAsCompanyRoutes() throws Exception {
        TenantContextHolder tenantContextHolder = mock(TenantContextHolder.class);
        CompanySubscriptionAccessService accessService = mock(CompanySubscriptionAccessService.class);
        SubscriptionAccessFilter filter = new SubscriptionAccessFilter(
                tenantContextHolder, accessService, mock(tools.jackson.databind.ObjectMapper.class)
        );
        AtomicBoolean endpointReached = new AtomicBoolean(false);

        filter.doFilter(
                new MockHttpServletRequest("POST", "/api/v1/company-tools"),
                new MockHttpServletResponse(),
                (ignoredRequest, ignoredResponse) -> endpointReached.set(true)
        );

        assertTrue(endpointReached.get());
        verify(tenantContextHolder, never()).requireCurrentTenant();
    }

    @Test
    void leavesAnonymousRequestsToTheProtectedRouteAuthenticationWithoutResolvingDunning() throws Exception {
        TenantContextHolder tenants = mock(TenantContextHolder.class);
        CompanySubscriptionAccessService access = mock(CompanySubscriptionAccessService.class);
        SubscriptionAccessFilter filter = new SubscriptionAccessFilter(tenants, access, mock(tools.jackson.databind.ObjectMapper.class));
        AtomicBoolean continued = new AtomicBoolean(false);
        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/company/billing-control/contracts"),
                new MockHttpServletResponse(), (request, response) -> continued.set(true));
        assertTrue(continued.get());
        verify(tenants, never()).requireCurrentTenant();
        verify(access, never()).resolveAccessLevel(org.mockito.ArgumentMatchers.any());
    }
}
