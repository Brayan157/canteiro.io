package com.renovar.canteiro.io.payables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.payables.domain.Payable;
import com.renovar.canteiro.io.payables.domain.PayableRepository;
import com.renovar.canteiro.io.payables.domain.PayableSupplierInvoiceRepository;
import com.renovar.canteiro.io.payables.domain.PayableSupplierInvoiceRepository.Source;
import com.renovar.canteiro.io.payables.domain.SupplierRepository;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PayableSupplierInvoiceService {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService access;
    private final PayableRepository payables;
    private final PayableSupplierInvoiceRepository sources;
    private final CompanyRepository companies;
    private final SupplierRepository suppliers;
    private final WorkforceRepository workforce;
    private final StorageProvider storage;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional
    public UploadResult upload(UUID groupId, String originalFilename, String contentType, byte[] bytes) {
        var tenant = tenants.requireCurrentTenant();
        access.requirePermission(AccessModule.PAYABLES, AccessAction.READ);
        if (access.requireChangeAuthorization(AccessModule.PAYABLES, ChangeOperation.CREATE) != ChangeAuthorizationMode.DIRECT) {
            throw new AccessDeniedException("Supplier invoice attachment requires direct creation authority");
        }
        validateFile(originalFilename, contentType, bytes);
        if (!sources.lockGroup(tenant.companyId(), groupId)) throw missing();
        var titles = availableGroup(tenant, groupId);
        String hash = digest(bytes);
        var previous = sources.find(tenant.companyId(), groupId);
        if (previous.isPresent()) {
            var source = previous.get();
            if (!source.sha256().equals(hash) || source.sizeBytes() != bytes.length) throw conflict("GROUP_HAS_SUPPLIER_INVOICE");
            return new UploadResult(source, false);
        }

        var invoice = SupplierNfeParser.parse(bytes);
        validateMatch(tenant.companyId(), titles, invoice);
        String storageKey = "payables/supplier-invoice/" + tenant.companyId() + "/" + groupId + "/" + UUID.randomUUID();
        var source = new Source(groupId, invoice.accessKey(), invoice.number(), invoice.issuedOn(), storageKey,
                hash, bytes.length, clock.instant());
        if (!sources.insert(tenant.companyId(), tenant.userId(), source)) throw conflict("SUPPLIER_INVOICE_KEY_ALREADY_LINKED");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) storage.delete(storageKey);
            }
        });
        storage.store(storageKey, bytes);
        record(AuditAction.CREATE, groupId);
        return new UploadResult(source, true);
    }

    @Transactional(readOnly = true)
    public Source read(UUID groupId) {
        return existing(tenants.requireCurrentTenant(), groupId);
    }

    @Transactional
    public Download download(UUID groupId) {
        access.requirePermission(AccessModule.PAYABLES, AccessAction.EXPORT);
        var source = existing(tenants.requireCurrentTenant(), groupId);
        byte[] bytes = storage.load(source.storageKey());
        if (bytes.length != source.sizeBytes() || !digest(bytes).equals(source.sha256())) {
            throw new IllegalStateException("Stored supplier invoice did not pass integrity validation");
        }
        record(AuditAction.EXPORT, groupId);
        return new Download(source.filename(), bytes);
    }

    private Source existing(TenantContext tenant, UUID groupId) {
        access.requirePermission(AccessModule.PAYABLES, AccessAction.READ);
        availableGroup(tenant, groupId);
        return sources.find(tenant.companyId(), groupId).orElseThrow(PayableSupplierInvoiceService::missing);
    }

    private List<Payable> availableGroup(TenantContext tenant, UUID groupId) {
        var titles = payables.findByGroup(tenant.companyId(), groupId);
        if (titles.isEmpty()) throw missing();
        for (var workId : titles.stream().map(Payable::getWorkId).filter(Objects::nonNull).distinct().toList()) {
            if (!workforce.hasGrant(tenant.companyId(), workId, tenant.userId(), WorkOperation.READ_FINANCIAL, clock.instant())) {
                throw missing();
            }
        }
        return titles;
    }

    private void validateMatch(UUID companyId, List<Payable> titles, SupplierNfeParser.Invoice invoice) {
        UUID supplierId = titles.getFirst().getSupplierId();
        if (supplierId == null || titles.stream().anyMatch(title -> !supplierId.equals(title.getSupplierId())
                || title.getCurrency() != CurrencyCode.BRL || title.getTaxObligationId() != null)) {
            throw conflict("SUPPLIER_INVOICE_GROUP_MISMATCH");
        }
        var supplier = suppliers.find(companyId, supplierId).orElseThrow(() -> conflict("SUPPLIER_INVOICE_GROUP_MISMATCH"));
        var company = companies.findById(companyId).orElseThrow(PayableSupplierInvoiceService::missing);
        if (!invoice.issuerDocument().equals(document(supplier.document()))
                || !invoice.recipientDocument().equals(document(company.getDocument()))) {
            throw conflict("SUPPLIER_INVOICE_PARTY_MISMATCH");
        }
        if (invoice.installments().isEmpty()) return;
        var order = Comparator.comparing(SupplierNfeParser.Installment::dueOn).thenComparing(SupplierNfeParser.Installment::amount);
        var declared = invoice.installments().stream().sorted(order).toList();
        var official = titles.stream().map(title -> new SupplierNfeParser.Installment(title.getDueOn(), title.getOriginalAmount()))
                .sorted(order).toList();
        if (official.size() != declared.size()) throw conflict("SUPPLIER_INVOICE_INSTALLMENT_MISMATCH");
        for (int index = 0; index < official.size(); index++) {
            if (order.compare(official.get(index), declared.get(index)) != 0) throw conflict("SUPPLIER_INVOICE_INSTALLMENT_MISMATCH");
        }
    }

    private void record(AuditAction action, UUID groupId) {
        audit.recordDirectAction(AuditModule.PAYABLES, action, "PayableSupplierInvoice", groupId, null, null,
                Map.of("documentType", "NFE_XML"));
    }

    private static String document(String value) {
        return value == null ? "" : value.replaceAll("[.\\-/\\s]", "");
    }

    private static void validateFile(String filename, String contentType, byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES || filename == null
                || !filename.toLowerCase(Locale.ROOT).endsWith(".xml")
                || !("application/xml".equalsIgnoreCase(contentType) || "text/xml".equalsIgnoreCase(contentType))) {
            throw new IllegalArgumentException("NF-e requires an XML attachment up to 10 MiB");
        }
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static ApiException conflict(String reason) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "Supplier invoice cannot be linked to this payable group", List.of(), reason);
    }

    private static TenantResourceNotFoundException missing() {
        return new TenantResourceNotFoundException("Supplier invoice");
    }

    public record UploadResult(Source source, boolean created) { }
    public record Download(String filename, byte[] content) { }
}
