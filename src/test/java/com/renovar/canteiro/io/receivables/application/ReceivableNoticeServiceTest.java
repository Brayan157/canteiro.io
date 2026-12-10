package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContact;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContactRepository;
import com.renovar.canteiro.io.notifications.application.NotificationPort;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableFinancialPosition;
import com.renovar.canteiro.io.receivables.domain.ReceivableReadProjection;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableStatus;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReceivableNoticeServiceTest {
    private final UUID company = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private final UUID title = UUID.randomUUID();
    private final UUID contract = UUID.randomUUID();
    private final UUID work = UUID.randomUUID();
    private final UUID customer = UUID.randomUUID();
    private final UUID installment = UUID.randomUUID();
    private final UUID operation = UUID.randomUUID();
    private final UUID contact = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-07T18:00:00Z");
    private final LocalDate due = LocalDate.parse("2026-12-03");
    private final TenantContextHolder tenants = mock(TenantContextHolder.class);
    private final AccessAuthorizationService authorization = mock(AccessAuthorizationService.class);
    private final WorkforceRepository workforce = mock(WorkforceRepository.class);
    private final ReceivableRepository titles = mock(ReceivableRepository.class);
    private final FinalCustomerContactRepository contacts = mock(FinalCustomerContactRepository.class);
    private final ReceivableNoticeRepository records = mock(ReceivableNoticeRepository.class);
    private final NotificationPort notification = mock(NotificationPort.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);

    @Test
    void sendsOnlyOfficialOutstandingAmountAndReplaysWithoutSendingAgain() {
        var service = service();
        when(records.reserve(any(), eq(company), eq(user), eq(operation), eq(contract), eq(title))).thenReturn(true);
        var first = service.send(title, operation);
        assertThat(first.item().status()).isEqualTo(ReceivableNoticeService.Status.SENT);
        when(records.findByOperation(company, title, operation)).thenReturn(Optional.of(first.item()));
        assertThat(service.send(title, operation).replayed()).isTrue();
        verify(notification).send(argThat(e -> e.recipient().equals("pagamentos@example.test")
                && e.content().contains("BRL 100.25") && !e.content().contains("150.50")));
    }

    @Test
    void smtpFailureIsAmbiguousAndCannotBeRetriedViaSameOperation() {
        var service = service();
        when(records.reserve(any(), eq(company), eq(user), eq(operation), eq(contract), eq(title))).thenReturn(true);
        doThrow(new IllegalStateException("SMTP diagnostic not for the client")).when(notification).send(any(EmailNotification.class));
        var first = service.send(title, operation);
        assertThat(first.item().status()).isEqualTo(ReceivableNoticeService.Status.DELIVERY_UNKNOWN);
        when(records.findByOperation(company, title, operation)).thenReturn(Optional.of(first.item()));
        when(records.unresolved(company, title)).thenReturn(Optional.of(first.item()));
        assertThat(service.send(title, operation).replayed()).isTrue();
        assertThat(service.history(title).blockedReason()).isEqualTo(ReceivableNoticeService.Block.DELIVERY_UNCERTAIN);
        assertThatThrownBy(() -> service.send(title, UUID.randomUUID())).isInstanceOf(ApiException.class);
        verify(notification).send(any(EmailNotification.class));
    }

    @Test
    void replaysTheSuccessfulReservationWhenItBecomesVisibleDuringAvailabilityCheck() {
        var service = service();
        var item = new ReceivableNoticeService.ReceivableNoticeItem(UUID.randomUUID(), ReceivableNoticeService.Status.SENDING,
                now, null, CurrencyCode.BRL, "100.25", due);
        when(records.findByOperation(company, title, operation)).thenReturn(Optional.empty(), Optional.of(item));
        when(records.unresolved(company, title)).thenReturn(Optional.of(item));
        assertThat(service.send(title, operation)).isEqualTo(new ReceivableNoticeService.Outcome(item, true));
        verify(records, never()).reserve(any(), any(), any(), any(), any(), any());
        verify(notification, never()).send(any());
    }

    @Test
    void deniesUnavailableContactBeforePersistingOrSending() {
        var service = service();
        when(contacts.findByFinalCustomerIdAndCompanyId(customer, company)).thenReturn(List.of());
        var state = service.history(title);
        assertThat(state.blockedReason()).isEqualTo(ReceivableNoticeService.Block.PRIMARY_CONTACT_UNAVAILABLE);
        assertThatThrownBy(() -> service.send(title, operation)).isInstanceOf(ApiException.class);
        verify(records, never()).reserve(any(), any(), any(), any(), any(), any());
        verify(notification, never()).send(any());
    }

    @Test
    void cancelsBeforeSmtpIfTheTitleStopsBeingAccessibleAfterReservation() {
        var service = service();
        when(records.reserve(any(), eq(company), eq(user), eq(operation), eq(contract), eq(title))).thenReturn(true);
        when(workforce.hasGrant(company, work, user, WorkOperation.READ_FINANCIAL, now)).thenReturn(true, false);
        assertThat(service.send(title, operation).item().status()).isEqualTo(ReceivableNoticeService.Status.CANCELLED);
        verify(notification, never()).send(any());
    }

    @Test
    void requiresFinancialWorkScopeForHistoryAndSend() {
        var service = service();
        when(workforce.hasGrant(company, work, user, WorkOperation.READ_FINANCIAL, now)).thenReturn(false);
        assertThatThrownBy(() -> service.history(title)).isInstanceOf(TenantResourceNotFoundException.class);
        assertThatThrownBy(() -> service.send(title, operation)).isInstanceOf(TenantResourceNotFoundException.class);
        verify(records, never()).reserve(any(), any(), any(), any(), any(), any());
        verify(notification, never()).send(any());
    }

    private ReceivableNoticeService service() {
        when(tenants.requireCurrentTenant()).thenReturn(new TenantContext(user, company));
        when(authorization.hasPermission(AccessModule.RECEIVABLES, AccessAction.SEND_NOTICE)).thenReturn(true);
        when(workforce.hasGrant(company, work, user, WorkOperation.READ_FINANCIAL, now)).thenReturn(true);
        var balance = new ReceivableFinancialPosition(ReceivableFinancialPosition.Status.PARTIALLY_RECEIVED,
                new BigDecimal("10.00"), new BigDecimal("5.00"), new BigDecimal("135.50"),
                new BigDecimal("35.25"), new BigDecimal("100.25"));
        var projection = new ReceivableReadProjection(title, "REC-01", null, contract, "Contrato", null, null,
                work, "Obra", null, customer, "Cliente", installment, "COB-01", UUID.randomUUID(), null, null,
                null, due, ReceivableStatus.PARTIALLY_RECEIVED, CurrencyCode.BRL, new BigDecimal("150.50"),
                now, now, balance, null, null, null);
        when(titles.findReadByIdAndCompanyId(title, company)).thenReturn(Optional.of(projection));
        when(contacts.findByFinalCustomerIdAndCompanyId(customer, company)).thenReturn(List.of(
                FinalCustomerContact.rehydrate(contact, company, customer, "Financeiro", "pagamentos@example.test",
                        null, true, true, now, now)));
        var companyProfile = mock(Company.class);
        when(companyProfile.isActive()).thenReturn(true);
        when(companyProfile.getCorporateName()).thenReturn("Empresa de teste");
        when(companies.findById(company)).thenReturn(Optional.of(companyProfile));
        when(transactionManager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        return new ReceivableNoticeService(tenants, authorization, workforce, titles, contacts, records, notification,
                companies, transactionManager, Clock.fixed(now, ZoneOffset.UTC), true);
    }
}
