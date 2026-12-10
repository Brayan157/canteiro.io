package com.renovar.canteiro.io.documents.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.documents.domain.ContractDocument;
import com.renovar.canteiro.io.documents.domain.ContractDocument.Origin;
import com.renovar.canteiro.io.documents.domain.ContractDocument.PeriodRevision;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;
import com.renovar.canteiro.io.documents.domain.ContractDocumentRepository;
import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner;
import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner.Verdict;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.PrivateAttachmentCipher;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ContractDocumentService {
    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final int MAX_PAGES = 100;
    private static final int MAX_PAGE_TREE_NODES = 1024;
    private final ContractDocumentRepository documents;
    private final AccessAuthorizationService authorization;
    private final TenantContextHolder tenants;
    private final AuditEventRecorder audit;
    private final StorageProvider storage;
    private final ObjectProvider<PrivateAttachmentCipher> cipher;
    private final ObjectProvider<AsoAttachmentScanner> scanner;
    private final Clock clock;

    public ContractDocumentService(ContractDocumentRepository documents, AccessAuthorizationService authorization,
                                   TenantContextHolder tenants, AuditEventRecorder audit, StorageProvider storage,
                                   ObjectProvider<PrivateAttachmentCipher> cipher, ObjectProvider<AsoAttachmentScanner> scanner,
                                   Clock clock) {
        this.documents = documents;
        this.authorization = authorization;
        this.tenants = tenants;
        this.audit = audit;
        this.storage = storage;
        this.cipher = cipher;
        this.scanner = scanner;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ContractDocument metadata(UUID parent, Long employmentVersion) {
        return document(origin(parent, employmentVersion, false));
    }

    @Transactional
    public Upload upload(UUID parent, Long employmentVersion, InputStream file, String mediaType) {
        return upload(origin(parent, employmentVersion, true), file, mediaType);
    }

    @Transactional(readOnly = true)
    public ContractDocument periodMetadata(PeriodRevision period) {
        return document(periodOrigin(period, false));
    }

    @Transactional
    public Upload uploadPeriod(PeriodRevision period, InputStream file, String mediaType) {
        return upload(periodOrigin(period, true), file, mediaType);
    }

    @Transactional
    public byte[] downloadPeriod(PeriodRevision period) {
        return download(periodOrigin(period, false));
    }

    private Upload upload(Origin origin, InputStream file, String mediaType) {
        byte[] pdf = readPdf(file, mediaType);
        String digest = sha256(pdf);
        var current = documents.find(origin);
        if (current.isPresent()) {
            if (digest.equals(current.get().sha256())) {
                return new Upload(current.get(), false);
            }
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "This contract record already has a different PDF");
        }
        var encryption = requireCipher();
        var inspector = scanner.getIfAvailable();
        Verdict verdict = inspector == null ? Verdict.INCONCLUSIVE : inspector.scan(pdf);
        if (verdict == Verdict.INCONCLUSIVE) {
            throw unavailable("CONTRACT_DOCUMENT_SCAN_UNAVAILABLE");
        }
        if (verdict != Verdict.CLEAN) {
            throw invalidPdf();
        }
        var document = new ContractDocument(UUID.randomUUID(), pdf.length, digest, clock.instant());
        String key = origin.storageKey(document.id());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(key);
                }
            }
        });
        try {
            storage.store(key, encryption.encrypt(context(origin, document), pdf));
        } catch (IllegalStateException exception) {
            throw unavailable("CONTRACT_DOCUMENT_STORAGE_UNAVAILABLE");
        }
        documents.insert(origin, document, tenants.requireCurrentTenant().userId());
        record(origin, document, AuditAction.CREATE);
        return new Upload(document, true);
    }

    @Transactional
    public byte[] download(UUID parent, Long employmentVersion) {
        return download(origin(parent, employmentVersion, false));
    }

    private byte[] download(Origin origin) {
        ContractDocument document = document(origin);
        var encryption = requireCipher();
        byte[] pdf;
        try (InputStream input = storage.openStream(origin.storageKey(document.id()))) {
            byte[] envelope = input.readNBytes(document.sizeBytes() + 29);
            pdf = encryption.decrypt(context(origin, document), document.sizeBytes(), envelope);
        } catch (IllegalStateException | IOException exception) {
            throw unavailable("CONTRACT_DOCUMENT_CONTENT_UNAVAILABLE");
        }
        if (!document.sha256().equals(sha256(pdf))) {
            throw unavailable("CONTRACT_DOCUMENT_CONTENT_UNAVAILABLE");
        }
        record(origin, document, AuditAction.VIEW_SENSITIVE);
        return pdf;
    }

    private Origin origin(UUID parent, Long version, boolean write) {
        boolean employment = version != null;
        AccessModule module = employment ? AccessModule.EMPLOYEES : AccessModule.CONTRACTS;
        authorization.requirePermission(module, AccessAction.VIEW_CONTRACT_DOCUMENT);
        if (employment) {
            authorization.requirePermission(module, AccessAction.VIEW_EMPLOYMENT_TERMS);
        } else {
            authorization.requirePermission(module, AccessAction.READ);
            authorization.requirePermission(AccessModule.WORKS, AccessAction.READ);
        }
        if (write) {
            authorization.requirePermission(module, AccessAction.MANAGE_CONTRACT_DOCUMENT);
            if (employment) {
                authorization.requirePermission(module, AccessAction.MANAGE_EMPLOYMENT_TERMS);
            } else if (authorization.requireChangeAuthorization(module, ChangeOperation.UPDATE) != ChangeAuthorizationMode.DIRECT) {
                throw new AccessDeniedException("A direct contract update authorization is required for document upload");
            }
        }
        return documents.origin(tenants.requireCurrentTenant().companyId(), parent, version, write)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract document origin"));
    }

    private Origin periodOrigin(PeriodRevision period, boolean write) {
        AccessModule module = period.kind() == Kind.VACATION ? AccessModule.VACATIONS : AccessModule.NOTICE_PERIODS;
        authorization.requirePermission(module, AccessAction.READ);
        authorization.requirePermission(module, AccessAction.VIEW_PERIOD_DOCUMENT);
        if (write) {
            authorization.requirePermission(module, AccessAction.MANAGE_PERIOD_DOCUMENT);
        }
        return documents.periodOrigin(tenants.requireCurrentTenant().companyId(), period, write)
                .orElseThrow(() -> new TenantResourceNotFoundException("Employment period revision"));
    }

    private ContractDocument document(Origin origin) {
        return documents.find(origin).orElseThrow(() -> new TenantResourceNotFoundException("Contract document"));
    }

    private void record(Origin origin, ContractDocument document, AuditAction action) {
        PeriodRevision period = origin.period();
        if (period != null) {
            AuditModule module = period.kind() == Kind.VACATION ? AuditModule.VACATIONS : AuditModule.NOTICE_PERIODS;
            audit.recordDirectAction(module, action, "EmploymentPeriodDocument", document.id(), null, null,
                    Map.of("employmentId", period.employmentId(), "periodId", period.periodId(), "version", period.version()));
            return;
        }
        boolean employment = origin.employmentVersion() != null;
        Map<String, Object> reference = employment
                ? Map.of("employmentId", origin.employmentId(), "employmentVersion", origin.employmentVersion())
                : Map.of("workId", origin.workId(), "contractId", origin.contractId());
        audit.recordDirectAction(employment ? AuditModule.EMPLOYEES : AuditModule.CONTRACTS,
                action, "ContractDocument", document.id(), null, null, reference);
    }

    private String context(Origin origin, ContractDocument document) {
        return origin.storageKey(document.id()) + "|application/pdf|" + document.sizeBytes() + "|" + document.sha256();
    }

    private PrivateAttachmentCipher requireCipher() {
        var value = cipher.getIfAvailable();
        if (value == null) {
            throw unavailable("CONTRACT_DOCUMENT_STORAGE_UNAVAILABLE");
        }
        return value;
    }

    private byte[] readPdf(InputStream file, String mediaType) {
        if (!"application/pdf".equalsIgnoreCase(mediaType)) {
            throw invalidPdf();
        }
        try {
            byte[] data = file.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) {
                throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, ErrorCode.VALIDATION_FAILED, "PDF exceeds 10 MiB");
            }
            if (data.length < 5 || !"%PDF-".equals(new String(data, 0, 5, StandardCharsets.US_ASCII))) {
                throw invalidPdf();
            }
            try (var pdf = Loader.loadPDF(data)) {
                if (pdf.isEncrypted() || !validPageTree(pdf.getDocumentCatalog().getPages().getCOSObject(), pdf.getNumberOfPages())) {
                    throw invalidPdf();
                }
            }
            return data;
        } catch (IOException | IllegalArgumentException exception) {
            throw invalidPdf();
        }
    }

    private boolean validPageTree(COSDictionary root, int declaredPages) {
        if (declaredPages < 1 || declaredPages > MAX_PAGES || !COSName.PAGES.equals(root.getCOSName(COSName.TYPE))) {
            return false;
        }
        var pending = new ArrayDeque<COSDictionary>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<COSDictionary, Boolean>());
        pending.push(root);
        int pages = 0;
        while (!pending.isEmpty()) {
            var node = pending.pop();
            if (!seen.add(node)) {
                return false;
            }
            COSName type = node.getCOSName(COSName.TYPE);
            if (COSName.PAGE.equals(type)) {
                if (node.containsKey(COSName.KIDS) || ++pages > declaredPages) {
                    return false;
                }
                continue;
            }
            if (!COSName.PAGES.equals(type) || !(node.getDictionaryObject(COSName.KIDS) instanceof COSArray children)
                    || children.size() + pending.size() + seen.size() > MAX_PAGE_TREE_NODES) {
                return false;
            }
            for (int index = 0; index < children.size(); index++) {
                if (!(children.getObject(index) instanceof COSDictionary child)) {
                    return false;
                }
                pending.push(child);
            }
        }
        return pages == declaredPages;
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private ApiException invalidPdf() {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                "A supported, non-encrypted PDF of 1 to 100 pages is required");
    }

    private ApiException unavailable(String reason) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.INTERNAL_ERROR,
                "The private contract document is temporarily unavailable", List.of(), reason);
    }

    public record Upload(ContractDocument document, boolean created) { }
}
