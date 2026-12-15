package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.receivables.domain.Invoice;
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachment;
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachmentRepository;
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachmentType;
import com.renovar.canteiro.io.receivables.domain.InvoiceRepository;
import com.renovar.canteiro.io.receivables.domain.InvoiceStatus;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PreserveInvoiceXmlFiscalSnapshotUseCase {
    private static final String PROFILE = "NFSE_NACIONAL_1_01";
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final InvoiceRepository invoices;
    private static final int MAX_XML_BYTES = 10 * 1024 * 1024;
    private static final String ORIGINAL_XML_FILENAME = "nfse-original.xml";
    private final ReadInvoiceAttachmentsUseCase attachments;
    private final InvoiceAttachmentRepository attachmentRepository;
    private final StorageProvider storage;
    private final PreviewInvoiceXmlUseCase xml;
    private final InvoiceXmlFiscalSnapshotRepository snapshots;
    private final AuditEventRecorder audit;
    private final ReceivablePayerService payers;
    private final Clock clock;

    @Transactional(readOnly = true)
    public View read(UUID invoiceId) {
        authorization.requirePermission(AccessModule.INVOICES, AccessAction.READ);
        UUID companyId = tenants.requireCurrentTenant().companyId();
        Invoice invoice = invoices.findByIdAndCompanyId(invoiceId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Invoice"));
        var snapshot = snapshots.find(companyId, invoiceId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Invoice XML fiscal snapshot"));
        return new View(invoice, snapshot, false);
    }

    @Transactional
    public View preserve(UUID invoiceId, UUID attachmentId) {
        var tenant = authorizeConfirmation();
        Invoice invoice = lockInvoice(invoiceId, tenant);
        UUID companyId = tenant.companyId();
        var attachment = attachments.requireAttachment(invoice, attachmentId);
        var existing = snapshots.find(companyId, invoiceId);
        if (existing.isPresent()) {
            var snapshot = existing.get();
            if (!attachmentId.equals(snapshot.attachmentId())) {
                throw conflict("Esta NF já tem outro XML confirmado.");
            }
            return new View(invoice, snapshot, false);
        }
        requireRegisteredInvoice(invoice);
        if (attachment.getAttachmentType() != InvoiceAttachmentType.XML) {
            throw new IllegalArgumentException("Anexe o XML da NF.");
        }
        var evidence = inspect(invoice, attachments.verifiedContent(attachment));
        return persist(invoice, tenant, attachmentId, evidence);
    }

    @Transactional
    public View preserveUploaded(UUID invoiceId, byte[] bytes) {
        var tenant = authorizeConfirmation();
        Invoice invoice = lockInvoice(invoiceId, tenant);
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_XML_BYTES) {
            throw new IllegalArgumentException("O XML fiscal deve ter entre 1 byte e 10 MB.");
        }
        var existing = snapshots.find(tenant.companyId(), invoiceId);
        if (existing.isPresent()) {
            var snapshot = existing.get();
            var attachment = attachments.requireAttachment(invoice, snapshot.attachmentId());
            if (!java.util.Arrays.equals(attachments.verifiedContent(attachment), bytes)) {
                throw conflict("Esta NF já tem outro XML confirmado.");
            }
            return new View(invoice, snapshot, false);
        }
        requireRegisteredInvoice(invoice);
        var evidence = inspect(invoice, bytes);
        var attachment = storeOriginal(invoice, tenant, bytes);
        return persist(invoice, tenant, attachment.getId(), evidence);
    }

    private TenantContext authorizeConfirmation() {
        authorization.requirePermission(AccessModule.INVOICES, AccessAction.READ);
        if (authorization.requireChangeAuthorization(AccessModule.INVOICES, ChangeOperation.CREATE)
                != ChangeAuthorizationMode.DIRECT) {
            throw new AccessDeniedException("Confirmar o XML fiscal exige permissão direta de criar NF.");
        }
        return tenants.requireCurrentTenant();
    }

    private Invoice lockInvoice(UUID invoiceId, TenantContext tenant) {
        return invoices.findByIdAndCompanyIdWithLock(invoiceId, tenant.companyId())
                .orElseThrow(() -> new TenantResourceNotFoundException("Invoice"));
    }

    private void requireRegisteredInvoice(Invoice invoice) {
        if (invoice.getStatus() != InvoiceStatus.REGISTERED) {
            throw conflict("O XML fiscal só pode ser confirmado em uma NF registrada.");
        }
    }

    private InvoiceAttachment storeOriginal(Invoice invoice, TenantContext tenant, byte[] bytes) {
        String storageKey = "invoices/" + tenant.companyId() + "/" + invoice.getId() + "/"
                + UUID.randomUUID() + "-" + ORIGINAL_XML_FILENAME;
        String hash = digest(bytes);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) storage.delete(storageKey);
            }
        });
        storage.store(storageKey, bytes);
        return attachmentRepository.save(InvoiceAttachment.create(tenant.companyId(), invoice.getId(),
                invoice.getContractId(), InvoiceAttachmentType.XML, ORIGINAL_XML_FILENAME, "application/xml",
                bytes.length, hash, storageKey, tenant.userId()));
    }

    private InspectedEvidence inspect(Invoice invoice, byte[] bytes) {
        var inspection = xml.inspectFiscal(invoice.getCompanyId(), invoice.getContractId(), bytes);
        if (inspection.issues().stream().anyMatch(NfseXmlPreviewParser.Issue::blocking)) {
            throw conflict("Os dados do XML precisam ser conferidos com a NF registrada.");
        }
        var parsed = inspection.parsed();
        String key = requireMatchingIdentity(invoice, parsed);
        return new InspectedEvidence(digest(key), facts(parsed), parsed.customerDocument());
    }

    private View persist(Invoice invoice, TenantContext tenant, UUID attachmentId, InspectedEvidence evidence) {
        UUID invoiceId = invoice.getId();
        UUID companyId = tenant.companyId();
        var snapshot = new InvoiceXmlFiscalSnapshot(invoiceId, companyId, invoice.getContractId(), attachmentId,
                PROFILE, "BRL", evidence.facts(), tenant.userId(), clock.instant().truncatedTo(ChronoUnit.MICROS));
        if (!snapshots.insert(snapshot, evidence.identityHash())) {
            throw conflict("Esta NF já tem XML confirmado.");
        }
        audit.recordDirectAction(AuditModule.INVOICES, AuditAction.CREATE, "InvoiceXmlFiscalSnapshot",
                invoiceId, null, null, Map.of("origin", "direct", "operation", "confirm-invoice-xml"));
        payers.followInvoice(companyId, invoice.getContractId(), invoiceId, evidence.customerDocument());
        return new View(invoice, snapshot, true);
    }

    private String requireMatchingIdentity(Invoice invoice, NfseXmlPreviewParser.Parsed parsed) {
        var header = parsed.header();
        if (header.accessKey() == null) {
            throw conflict("O XML não traz a chave de acesso da NFS-e. Envie o XML da nota já autorizada.");
        }
        if (!header.number().value().matches("[0-9]+")
                || !invoice.getNumber().matches("[0-9]+")
                || !new BigInteger(header.number().value()).equals(new BigInteger(invoice.getNumber()))) {
            throw conflict("O número da NF no XML é diferente do número registrado.");
        }
        if (new BigDecimal(parsed.sourceTotals().commercialAmountCandidate().value()).compareTo(invoice.getTotalAmount()) != 0) {
            throw conflict("O valor da NF no XML é diferente do valor registrado.");
        }
        String key = header.accessKey().value();
        if (invoice.getAccessKey() != null && !invoice.getAccessKey().equals(key)) {
            throw conflict("O XML é de outra NF.");
        }
        return key;
    }

    private InvoiceXmlFiscalSnapshot.Facts facts(NfseXmlPreviewParser.Parsed parsed) {
        var dps = parsed.dps();
        validateDates(parsed.header().processedAt(), dps);
        if (!digitsOrMissing(dps.number()) || !digitsOrMissing(dps.series())
                || parsed.taxCandidates().stream().anyMatch(tax -> !digitsOrMissing(tax.withholdingIndicator()))) {
            throw new IllegalArgumentException("Identificação fiscal ou código de retenção inválido no XML.");
        }
        var fields = new LinkedHashMap<>(parsed.additionalTaxFields());
        fields.putAll(parsed.fiscalFacts());
        parsed.taxCandidates().stream().filter(tax -> "ISSQN".equals(tax.tax())).findFirst().ifPresent(tax -> {
            var indicator = tax.withholdingIndicator();
            if (indicator != null && "2".equals(indicator.value())) {
                fields.put("issWithholdingResponsible", new NfseXmlPreviewParser.Field("CUSTOMER", indicator.sourcePath()));
            } else if (indicator != null && "3".equals(indicator.value())) {
                fields.put("issWithholdingResponsible", new NfseXmlPreviewParser.Field("INTERMEDIARY", indicator.sourcePath()));
            }
        });
        if (parsed.substitutedAccessKey() != null) {
            var source = parsed.substitutedAccessKey();
            fields.put("substitutedAccessKeySha256",
                    new NfseXmlPreviewParser.Field(digest(source.value()), source.sourcePath()));
        }
        return new InvoiceXmlFiscalSnapshot.Facts(parsed.header().number(), parsed.header().processedAt(), dps,
                parsed.sourceTotals(), parsed.taxCandidates(), Map.copyOf(fields), parsed.signaturePresent(),
                parsed.substitutionIndicated(), parsed.issues().stream().map(NfseXmlPreviewParser.Issue::code).toList());
    }

    private void validateDates(NfseXmlPreviewParser.Field processedAt, NfseXmlPreviewParser.Dps dps) {
        try {
            if (processedAt != null) OffsetDateTime.parse(processedAt.value());
            if (dps.issuedAt() != null) OffsetDateTime.parse(dps.issuedAt().value());
            if (dps.competenceOn() != null) LocalDate.parse(dps.competenceOn().value());
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("Data fiscal inválida no XML.");
        }
    }

    private boolean digitsOrMissing(NfseXmlPreviewParser.Field value) {
        return value == null || value.value().matches("[0-9]+");
    }

    private String digest(String value) {
        return digest(value.getBytes(StandardCharsets.UTF_8));
    }

    private String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 não está disponível.", exception);
        }
    }

    private ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }

    private record InspectedEvidence(String identityHash, InvoiceXmlFiscalSnapshot.Facts facts, String customerDocument) { }

    public record View(Invoice invoice, InvoiceXmlFiscalSnapshot snapshot, boolean created) { }
}
