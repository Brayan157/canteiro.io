package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContact;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContactRepository;
import com.renovar.canteiro.io.notifications.application.NotificationPort;
import com.renovar.canteiro.io.notifications.domain.EmailNotification;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableReadProjection;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableStatus;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class ReceivableNoticeService {
    private static final Duration UNKNOWN_AFTER = Duration.ofMinutes(5);
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final WorkforceRepository workforce;
    private final ReceivableRepository titles;
    private final FinalCustomerContactRepository contacts;
    private final ReceivableNoticeRepository records;
    private final NotificationPort notification;
    private final CompanyRepository companies;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final boolean emailEnabled;

    public ReceivableNoticeService(TenantContextHolder tenants, AccessAuthorizationService authorization,
                                   WorkforceRepository workforce, ReceivableRepository titles,
                                   FinalCustomerContactRepository contacts, ReceivableNoticeRepository records,
                                   NotificationPort notification, CompanyRepository companies,
                                   PlatformTransactionManager transactionManager, Clock clock,
                                   @Value("${receivables.notices.email.enabled:false}") boolean emailEnabled) {
        this.tenants = tenants;
        this.authorization = authorization;
        this.workforce = workforce;
        this.titles = titles;
        this.contacts = contacts;
        this.records = records;
        this.notification = notification;
        this.companies = companies;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
        this.emailEnabled = emailEnabled;
    }

    public ReceivableNoticeHistory history(UUID receivableId) {
        TenantContext tenant = tenants.requireCurrentTenant();
        var title = scopedTitle(tenant, receivableId);
        Block reason = availability(tenant, title);
        return new ReceivableNoticeHistory(reason == null, reason, records.history(tenant.companyId(), receivableId).stream()
                .map(this::visibleState).toList());
    }

    public Outcome send(UUID receivableId, UUID operationId) {
        TenantContext tenant = tenants.requireCurrentTenant();
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.SEND_NOTICE);
        Pending pending = Objects.requireNonNull(transactions.execute(status -> reserve(tenant, receivableId, operationId)));
        if (pending.recipient() == null) {
            return new Outcome(visibleState(pending.item()), true);
        }
        ReceivableNoticeItem item = pending.item();
        ReceivableReadProjection latest;
        try {
            authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.SEND_NOTICE);
            latest = scopedTitle(tenant, receivableId);
        } catch (AccessDeniedException | TenantResourceNotFoundException exception) {
            return finish(tenant, item, Status.CANCELLED);
        }
        var recipient = primaryContact(tenant, latest);
        var company = companies.findById(tenant.companyId()).orElse(null);
        if (!collectible(latest) || recipient == null || !Objects.equals(pending.recipient().getId(), recipient.getId())
                || !pending.recipient().getEmail().equals(recipient.getEmail()) || !item.dueOn().equals(latest.dueOn())
                || item.currency() != latest.currency() || !item.outstandingAmount().equals(amount(latest))
                || company == null || !company.isActive()) {
            return finish(tenant, item, Status.CANCELLED);
        }
        try {
            notification.send(new EmailNotification(recipient.getEmail(), "Aviso de cobrança",
                    "Empresa: " + company.getCorporateName()
                            + "\nTítulo: " + (latest.reference() == null ? "sem referência" : latest.reference())
                            + "\nObra: " + latest.workName()
                            + "\nSaldo em aberto: " + item.currency() + " " + item.outstandingAmount()
                            + "\nVencimento: " + item.dueOn()
                            + "\n\nEntre em contato com a empresa contratada para tratar do pagamento."));
        } catch (RuntimeException exception) {
            return finish(tenant, item, Status.DELIVERY_UNKNOWN);
        }
        return finish(tenant, item, Status.SENT);
    }

    private Pending reserve(TenantContext tenant, UUID receivableId, UUID operationId) {
        var title = scopedTitle(tenant, receivableId);
        var previous = records.findByOperation(tenant.companyId(), receivableId, operationId);
        if (previous.isPresent()) {
            return new Pending(previous.get(), null);
        }
        var reason = availability(tenant, title);
        if (reason != null) {
            return records.findByOperation(tenant.companyId(), receivableId, operationId)
                    .map(existing -> new Pending(existing, null)).orElseThrow(() -> conflict(reason));
        }
        var recipient = primaryContact(tenant, title);
        if (recipient == null) throw conflict(Block.PRIMARY_CONTACT_UNAVAILABLE);
        var item = new ReceivableNoticeItem(UUID.randomUUID(), Status.SENDING, clock.instant().truncatedTo(ChronoUnit.MICROS), null, title.currency(),
                amount(title), title.dueOn());
        if (!records.reserve(item, tenant.companyId(), tenant.userId(), operationId, title.contractId(), receivableId)) {
            return records.findByOperation(tenant.companyId(), receivableId, operationId)
                    .map(existing -> new Pending(existing, null)).orElseThrow(() -> conflict(Block.DELIVERY_IN_PROGRESS));
        }
        return new Pending(item, recipient);
    }

    private Outcome finish(TenantContext tenant, ReceivableNoticeItem item, Status status) {
        Instant sentAt = status == Status.SENT ? clock.instant().truncatedTo(ChronoUnit.MICROS) : null;
        records.finish(tenant.companyId(), item.id(), status, sentAt);
        return new Outcome(item.withStatus(status, sentAt), false);
    }

    private ReceivableReadProjection scopedTitle(TenantContext tenant, UUID receivableId) {
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        var title = titles.findReadByIdAndCompanyId(receivableId, tenant.companyId())
                .orElseThrow(() -> new TenantResourceNotFoundException("Receivable"));
        if (!workforce.hasGrant(tenant.companyId(), title.workId(), tenant.userId(), WorkOperation.READ_FINANCIAL,
                clock.instant())) {
            throw new TenantResourceNotFoundException("Receivable");
        }
        return title;
    }

    private Block availability(TenantContext tenant, ReceivableReadProjection title) {
        if (!authorization.hasPermission(AccessModule.RECEIVABLES, AccessAction.SEND_NOTICE)) return Block.NO_SEND_PERMISSION;
        if (!emailEnabled) return Block.CHANNEL_DISABLED;
        var unresolved = records.unresolved(tenant.companyId(), title.id()).map(this::visibleState);
        if (unresolved.isPresent()) return unresolved.get().status() == Status.SENDING
                ? Block.DELIVERY_IN_PROGRESS : Block.DELIVERY_UNCERTAIN;
        if (!collectible(title)) return Block.NO_OUTSTANDING_BALANCE;
        return primaryContact(tenant, title) == null ? Block.PRIMARY_CONTACT_UNAVAILABLE : null;
    }

    private FinalCustomerContact primaryContact(TenantContext tenant, ReceivableReadProjection title) {
        var candidates = contacts.findByFinalCustomerIdAndCompanyId(title.finalCustomerId(), tenant.companyId())
                .stream().filter(contact -> contact.isActive() && contact.isPrimaryContact()).toList();
        return candidates.size() == 1 && validAddress(candidates.getFirst().getEmail()) ? candidates.getFirst() : null;
    }

    private static boolean validAddress(String email) {
        if (email == null) return false;
        try {
            var address = new InternetAddress(email, true);
            address.validate();
            return !address.isGroup() && email.equals(address.getAddress());
        } catch (AddressException exception) {
            return false;
        }
    }

    private ReceivableNoticeItem visibleState(ReceivableNoticeItem item) {
        if (item.status() == Status.SENDING && !item.createdAt().plus(UNKNOWN_AFTER).isAfter(clock.instant())) {
            return item.withStatus(Status.DELIVERY_UNKNOWN, null);
        }
        return item;
    }

    private static boolean collectible(ReceivableReadProjection title) {
        return title.status() != ReceivableStatus.CANCELLED && title.status() != ReceivableStatus.RENEGOTIATED
                && title.financialPosition().outstandingAmount().signum() > 0;
    }

    private static String amount(ReceivableReadProjection title) {
        return title.financialPosition().outstandingAmount().toPlainString();
    }

    private static ApiException conflict(Block reason) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "This receivable is not available for sending an email notice.", List.of(), reason.name());
    }

    public enum Status { SENDING, SENT, DELIVERY_UNKNOWN, CANCELLED }
    public enum Block { NO_SEND_PERMISSION, CHANNEL_DISABLED, NO_OUTSTANDING_BALANCE, PRIMARY_CONTACT_UNAVAILABLE,
        DELIVERY_IN_PROGRESS, DELIVERY_UNCERTAIN }

    public record ReceivableNoticeItem(UUID id, Status status, Instant createdAt, Instant sentAt, CurrencyCode currency,
                       String outstandingAmount, LocalDate dueOn) {
        ReceivableNoticeItem withStatus(Status next, Instant sentAt) {
            return new ReceivableNoticeItem(id, next, createdAt, sentAt, currency, outstandingAmount, dueOn);
        }
    }

    public record ReceivableNoticeHistory(boolean canSend, Block blockedReason, List<ReceivableNoticeItem> items) { }
    public record Outcome(ReceivableNoticeItem item, boolean replayed) { }
    private record Pending(ReceivableNoticeItem item, FinalCustomerContact recipient) { }
}
