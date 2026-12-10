package com.renovar.canteiro.io.employees.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Kind;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Scope;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Status;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachmentRepository;
import com.renovar.canteiro.io.employees.domain.AsoAttachmentScanner;
import com.renovar.canteiro.io.employees.infrastructure.security.ComplianceAttachmentCipher;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.time.Clock;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;

@Service
@Profile({"aso-synthetic & !aso-local", "aso-local & !aso-synthetic"})
public class EmployeeComplianceAttachmentService {
    private final EmployeeComplianceAttachmentRepository attachments;
    private final AsoAttachmentScanner scanner;
    private final Map<String, ComplianceAttachmentCipher> ciphers;
    private final StorageProvider asoStorage;
    private final StorageProvider certificateStorage;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final AuditEventRecorder audit;
    private final Clock clock;

    public EmployeeComplianceAttachmentService(EmployeeComplianceAttachmentRepository attachments, AsoAttachmentScanner scanner,
            Map<String, ComplianceAttachmentCipher> ciphers,
            @Qualifier("asoAttachmentStorage") StorageProvider asoStorage,
            @Qualifier("storageProvider") StorageProvider certificateStorage,
            TenantContextHolder tenants, AccessAuthorizationService authorization, AuditEventRecorder audit, Clock clock) {
        this.attachments = attachments;
        this.scanner = scanner;
        this.ciphers = ciphers;
        this.asoStorage = asoStorage;
        this.certificateStorage = certificateStorage;
        this.tenants = tenants;
        this.authorization = authorization;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public Upload upload(Kind kind, UUID employeeId, UUID recordId, MultipartFile file) {
        var scope = scope(kind, employeeId, recordId, true);
        lockRecord(scope);
        ComplianceAttachmentContent content;
        try (var stream = file.getInputStream()) {
            content = ComplianceAttachmentContent.read(stream, kind);
        } catch (IOException exception) {
            throw new IllegalArgumentException("Não foi possível ler o anexo.");
        }
        var previous = attachments.find(scope);
        if (previous.isPresent()) {
            var current = previous.orElseThrow();
            if (current.contentType().equals(content.contentType()) && current.sizeBytes() == content.bytes().length
                    && Arrays.equals(bytes(scope, current), content.bytes())) {
                return new Upload(current, false);
            }
            throw conflict("Este registro já tem anexo.");
        }
        var attachment = new EmployeeComplianceAttachment(UUID.randomUUID(), content.contentType(), content.bytes().length,
                Status.QUARANTINED, clock.instant());
        String key = scope.storageKey(attachment.id());
        byte[] encrypted = cipher(kind).encrypt(scope, attachment, content.bytes());
        var storage = storage(kind);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(key);
                }
            }
        });
        storage.store(key, encrypted);
        attachments.insert(scope, attachment);
        record(scope, attachment, AuditAction.CREATE);
        return new Upload(attachment, true);
    }

    @Transactional(readOnly = true)
    public EmployeeComplianceAttachment metadata(Kind kind, UUID employeeId, UUID recordId) {
        return attachment(scope(kind, employeeId, recordId, false));
    }

    @Transactional
    public EmployeeComplianceAttachment verify(Kind kind, UUID employeeId, UUID recordId) {
        var scope = scope(kind, employeeId, recordId, true);
        lockRecord(scope);
        var current = attachment(scope);
        if (current.status() != Status.QUARANTINED) {
            return current;
        }
        Status status = switch (scanner.scan(bytes(scope, current))) {
            case CLEAN -> Status.AVAILABLE;
            case DETECTED -> Status.REJECTED;
            case INCONCLUSIVE -> Status.QUARANTINED;
        };
        if (status == Status.QUARANTINED) {
            return current;
        }
        attachments.updateStatus(scope, status);
        var verified = new EmployeeComplianceAttachment(current.id(), current.contentType(), current.sizeBytes(),
                status, current.uploadedAt());
        record(scope, verified, AuditAction.UPDATE);
        return verified;
    }

    @Transactional
    public Download download(Kind kind, UUID employeeId, UUID recordId) {
        var scope = scope(kind, employeeId, recordId, false);
        var current = attachment(scope);
        if (current.status() != Status.AVAILABLE) {
            throw conflict("O anexo não está disponível para download.");
        }
        byte[] content = bytes(scope, current);
        record(scope, current, AuditAction.VIEW_SENSITIVE);
        return new Download(content, current.contentType());
    }

    private Scope scope(Kind kind, UUID employeeId, UUID recordId, boolean write) {
        authorization.requirePermission(AccessModule.EMPLOYEES, kind.category.read);
        authorization.requirePermission(AccessModule.EMPLOYEES, write ? kind.category.manage : kind.viewFile);
        return new Scope(tenants.requireCurrentTenant().companyId(), employeeId, recordId, kind);
    }

    private EmployeeComplianceAttachment attachment(Scope scope) {
        return attachments.find(scope).orElseThrow(() -> new TenantResourceNotFoundException("Attachment"));
    }

    private void lockRecord(Scope scope) {
        if (!attachments.lockRecord(scope)) {
            throw new TenantResourceNotFoundException("Employee record");
        }
    }

    private byte[] bytes(Scope scope, EmployeeComplianceAttachment attachment) {
        return cipher(scope.kind()).decrypt(scope, attachment, storage(scope.kind()).load(scope.storageKey(attachment.id())));
    }

    private ComplianceAttachmentCipher cipher(Kind kind) {
        String bean = switch (kind) {
            case ASO -> "asoAttachmentCipher";
            case CERTIFICATE -> "trainingCertificateCipher";
            case OCCUPATIONAL_EXAM -> "occupationalExamAttachmentCipher";
        };
        var cipher = ciphers.get(bean);
        if (cipher == null) {
            throw new IllegalStateException("A proteção de anexos não está configurada.");
        }
        return cipher;
    }

    private StorageProvider storage(Kind kind) {
        return kind == Kind.ASO ? asoStorage : certificateStorage;
    }

    private void record(Scope scope, EmployeeComplianceAttachment attachment, AuditAction action) {
        audit.recordDirectAction(AuditModule.EMPLOYEES, action, scope.kind().auditEntity, attachment.id(), null, null,
                Map.of("recordId", scope.recordId().toString(), "category", scope.kind().category.name(),
                        "status", attachment.status().name()));
    }

    private ApiException conflict(String detail) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, detail);
    }

    public record Upload(EmployeeComplianceAttachment attachment, boolean created) { }

    public record Download(byte[] bytes, String contentType) { }
}
