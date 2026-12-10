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
import com.renovar.canteiro.io.receivables.domain.InvoiceAttachmentType;
import com.renovar.canteiro.io.receivables.domain.ReceiptDocumentRepository;
import com.renovar.canteiro.io.receivables.domain.ReceiptDocumentRepository.Attachment;
import com.renovar.canteiro.io.receivables.domain.ReceiptDocumentRepository.BankAccount;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlement;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementEntryType;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementPaymentMethod;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementRepository;
import com.renovar.canteiro.io.receivables.domain.ReceivableSettlementStatus;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import com.renovar.canteiro.io.shared.infrastructure.pdf.ReceiptPdf;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Contas bancárias da empresa, conta de destino, comprovantes e recibo de um recebimento. */
@Service
@RequiredArgsConstructor
public class ReceivableReceiptDocumentService {
    static final int MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
    static final int MAX_ATTACHMENTS_PER_SETTLEMENT = 5;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Map<String, String> EXTENSIONS = Map.of("pdf", "application/pdf", "jpg", "image/jpeg",
            "jpeg", "image/jpeg", "png", "image/png");
    private static final Map<ReceivableSettlementPaymentMethod, String> METHODS = Map.of(
            ReceivableSettlementPaymentMethod.CASH, "Dinheiro", ReceivableSettlementPaymentMethod.PIX, "Pix",
            ReceivableSettlementPaymentMethod.BANK_TRANSFER, "Transferência bancária", ReceivableSettlementPaymentMethod.CHECK, "Cheque",
            ReceivableSettlementPaymentMethod.CREDIT_CARD, "Cartão de crédito", ReceivableSettlementPaymentMethod.DEBIT_CARD, "Cartão de débito",
            ReceivableSettlementPaymentMethod.OTHER, "Outro");

    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final ReceivableRepository receivables;
    private final ReceivableSettlementRepository settlements;
    private final ReceiptDocumentRepository documents;
    private final StorageProvider storage;
    private final AuditEventRecorder audits;
    private final Clock clock;

    public record CreateBankAccountCommand(String label, String bankName, String branch, String accountNumber) { }

    public record SettlementDocuments(UUID settlementId, BankAccount destination, List<Attachment> attachments) { }

    public record File(String filename, String contentType, byte[] content) { }

    // ----- Contas bancárias -----

    @Transactional(readOnly = true)
    public List<BankAccount> bankAccounts(boolean includeInactive) {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        return documents.bankAccounts(company, includeInactive);
    }

    @Transactional
    public BankAccount createBankAccount(CreateBankAccountCommand command) {
        UUID company = tenants.requireCurrentTenant().companyId();
        requireDirect(ChangeOperation.UPDATE, "Cadastrar conta bancária exige permissão direta no Contas a receber.");
        String label = text(command == null ? null : command.label(), "label", 80, true);
        if (label.length() < 2) throw invalid("label", "Informe um nome com pelo menos 2 letras.");
        String bank = text(command.bankName(), "bankName", 80, false);
        String branch = text(command.branch(), "branch", 20, false);
        String account = text(command.accountNumber(), "accountNumber", 30, false);
        boolean duplicated = documents.bankAccounts(company, false).stream()
                .anyMatch(existing -> existing.label().equalsIgnoreCase(label));
        if (duplicated) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "Já existe uma conta ativa com esse nome.", List.of(new FieldViolation("label", "Use outro nome.")), "BANK_ACCOUNT_LABEL_TAKEN");
        var created = new BankAccount(UUID.randomUUID(), company, label, bank, branch, account, true, clock.instant());
        documents.insertBankAccount(created);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("label", label);
        if (bank != null) after.put("bankName", bank);
        if (branch != null) after.put("branch", branch);
        if (account != null) after.put("accountNumber", account);
        audits.recordDirectAction(AuditModule.RECEIVABLES, AuditAction.CREATE, "CompanyBankAccount", created.id(), null, after,
                Map.of("operation", "create-bank-account"));
        return created;
    }

    @Transactional
    public void deactivateBankAccount(UUID bankAccountId) {
        UUID company = tenants.requireCurrentTenant().companyId();
        requireDirect(ChangeOperation.UPDATE, "Desativar conta bancária exige permissão direta no Contas a receber.");
        BankAccount account = documents.bankAccount(company, bankAccountId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Bank account"));
        if (!documents.deactivateBankAccount(company, bankAccountId, clock.instant())) return;
        audits.recordDirectAction(AuditModule.RECEIVABLES, AuditAction.DEACTIVATE, "CompanyBankAccount", bankAccountId,
                Map.of("label", account.label(), "active", true), Map.of("label", account.label(), "active", false),
                Map.of("operation", "deactivate-bank-account"));
    }

    /** Confere a conta de destino antes de registrar o recebimento. */
    @Transactional(readOnly = true)
    public void requireActiveDestination(UUID companyId, UUID bankAccountId) {
        if (bankAccountId == null) return;
        boolean active = documents.bankAccount(companyId, bankAccountId).map(BankAccount::active).orElse(false);
        if (!active) throw invalid("destinationAccountId", "Escolha uma conta bancária ativa da empresa.");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void linkDestination(UUID companyId, UUID settlementId, UUID bankAccountId) {
        if (bankAccountId == null) return;
        requireActiveDestination(companyId, bankAccountId);
        documents.linkDestination(companyId, settlementId, bankAccountId);
    }

    // ----- Comprovantes -----

    @Transactional(readOnly = true)
    public List<SettlementDocuments> documents(UUID receivableId) {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        receivables.findByIdAndCompanyId(receivableId, company).orElseThrow(() -> new TenantResourceNotFoundException("Receivable"));
        List<UUID> ids = settlements.findByReceivableIdAndCompanyId(receivableId, company).stream()
                .filter(value -> value.getEntryType() == ReceivableSettlementEntryType.SETTLEMENT)
                .map(ReceivableSettlement::getId).toList();
        var destinations = documents.destinations(company, ids);
        Map<UUID, List<Attachment>> attachments = new LinkedHashMap<>();
        for (Attachment attachment : documents.attachments(company, ids))
            attachments.computeIfAbsent(attachment.settlementId(), ignored -> new ArrayList<>()).add(attachment);
        return ids.stream().map(id -> new SettlementDocuments(id, destinations.get(id), attachments.getOrDefault(id, List.of()))).toList();
    }

    @Transactional
    public Attachment upload(UUID receivableId, UUID settlementId, String filename, String contentType, byte[] content) {
        var tenant = tenants.requireCurrentTenant();
        requireDirect(ChangeOperation.CREATE, "Anexar comprovante exige permissão direta no Contas a receber.");
        ReceivableSettlement settlement = settlement(tenant.companyId(), receivableId, settlementId);
        if (settlement.getEntryType() != ReceivableSettlementEntryType.SETTLEMENT)
            throw conflict("RECEIPT_ATTACHMENT_ONLY_FOR_SETTLEMENT", "Só um recebimento aceita comprovante; o estorno não.");
        if (documents.countAttachments(tenant.companyId(), settlementId) >= MAX_ATTACHMENTS_PER_SETTLEMENT)
            throw conflict("RECEIPT_ATTACHMENT_LIMIT", "Cada recebimento aceita até " + MAX_ATTACHMENTS_PER_SETTLEMENT + " comprovantes.");
        String safeName = filename(filename);
        String type = contentType(safeName, contentType, content);
        String sha256 = sha256(content);
        UUID id = UUID.randomUUID();
        String storageKey = "receivable-settlements/" + tenant.companyId() + "/" + settlementId + "/" + id + "-" + safeName;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) storage.delete(storageKey);
            }
        });
        storage.store(storageKey, content);
        var attachment = new Attachment(id, tenant.companyId(), settlementId, safeName, type, content.length, sha256, storageKey,
                tenant.userId(), clock.instant());
        documents.insertAttachment(attachment);
        audits.recordDirectAction(AuditModule.RECEIVABLES, AuditAction.CREATE, "ReceivableSettlementAttachment", id, null,
                Map.of("settlementId", settlementId.toString(), "receivableId", receivableId.toString(), "filename", safeName,
                        "contentType", type, "sha256", sha256),
                Map.of("operation", "attach-receipt-proof"));
        return attachment;
    }

    @Transactional(readOnly = true)
    public File download(UUID receivableId, UUID settlementId, UUID attachmentId) {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        settlement(company, receivableId, settlementId);
        Attachment attachment = documents.attachment(company, settlementId, attachmentId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Receipt attachment"));
        byte[] content;
        try {
            content = storage.load(attachment.storageKey());
        } catch (RuntimeException unavailable) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "O arquivo do comprovante não está disponível agora.", List.of(), "RECEIPT_ATTACHMENT_UNAVAILABLE");
        }
        if (content == null || content.length != attachment.contentSize() || !sha256(content).equals(attachment.sha256()))
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "O arquivo do comprovante não confere com o registrado.", List.of(), "RECEIPT_ATTACHMENT_INTEGRITY");
        return new File(attachment.originalFilename(), attachment.contentType(), content);
    }

    // ----- Recibo -----

    @Transactional
    public File receipt(UUID receivableId, UUID settlementId) {
        UUID company = tenants.requireCurrentTenant().companyId();
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.EXPORT);
        settlement(company, receivableId, settlementId);
        var data = documents.receiptData(company, settlementId).orElseThrow(() -> new TenantResourceNotFoundException("Receivable settlement"));
        if (data.entryType() != ReceivableSettlementEntryType.SETTLEMENT || data.status() != ReceivableSettlementStatus.CONFIRMED)
            throw conflict("RECEIPT_ONLY_FOR_CONFIRMED_SETTLEMENT", "Só um recebimento confirmado gera recibo.");
        if (data.reversed())
            throw conflict("RECEIPT_SETTLEMENT_REVERSED", "Este recebimento foi estornado e não gera recibo.");
        String amount = ReceiptPdf.money(data.amount(), data.currency().name());
        String words = data.currency().name().equals("BRL") ? " (" + ReceiptPdf.amountInWords(data.amount()) + ")" : "";
        String reference = data.receivableReference() == null ? "título " + data.receivableId() : "título " + data.receivableReference();
        String body = "Recebemos de " + data.payerName() + ", " + document(data.payerDocument()) + ", a importância de " + amount + words
                + ", referente ao " + reference + " do contrato " + data.contractName() + " (obra " + data.workName() + ").";
        List<ReceiptPdf.Field> fields = new ArrayList<>();
        fields.add(new ReceiptPdf.Field("Data do recebimento", DATE.format(data.receivedOn())));
        fields.add(new ReceiptPdf.Field("Forma de pagamento", METHODS.get(data.paymentMethod())));
        if (data.destination() != null) fields.add(new ReceiptPdf.Field("Conta de destino", data.destination().description()));
        fields.add(new ReceiptPdf.Field("Valor", amount));
        fields.add(new ReceiptPdf.Field("Observação", data.note()));
        fields.add(new ReceiptPdf.Field("Código do recebimento", data.settlementId().toString()));
        byte[] pdf = ReceiptPdf.render(new ReceiptPdf.Document("RECIBO", data.companyName(), document(data.companyDocument()), body, fields,
                "Recibo gerado pelo canteiro.io em " + DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm 'UTC'").withZone(java.time.ZoneOffset.UTC).format(clock.instant())
                        + ". Vale como comprovante do valor indicado, salvo estorno posterior registrado no sistema."));
        audits.recordDirectAction(AuditModule.RECEIVABLES, AuditAction.EXPORT, "ReceivableSettlement", settlementId, null,
                Map.of("receivableId", receivableId.toString(), "document", "receipt"), Map.of("operation", "export-receipt"));
        String name = "recibo-" + (data.receivableReference() == null ? settlementId.toString() : data.receivableReference()) + "-" + data.receivedOn() + ".pdf";
        return new File(name.replaceAll("[^A-Za-z0-9._-]", "-"), "application/pdf", pdf);
    }

    // ----- Apoio -----

    private ReceivableSettlement settlement(UUID company, UUID receivableId, UUID settlementId) {
        return settlements.findByIdAndCompanyId(settlementId, company)
                .filter(value -> value.getReceivableId().equals(receivableId))
                .orElseThrow(() -> new TenantResourceNotFoundException("Receivable settlement"));
    }

    private void requireDirect(ChangeOperation operation, String message) {
        if (authorization.requireChangeAuthorization(AccessModule.RECEIVABLES, operation) != ChangeAuthorizationMode.DIRECT)
            throw new AccessDeniedException(message);
    }

    static String document(String value) {
        if (value == null || value.isBlank()) return "";
        String digits = value.replaceAll("\\D", "");
        if (digits.matches("\\d{14}")) return "CNPJ " + digits.replaceFirst("(\\d{2})(\\d{3})(\\d{3})(\\d{4})(\\d{2})", "$1.$2.$3/$4-$5");
        if (digits.matches("\\d{11}")) return "CPF " + digits.replaceFirst("(\\d{3})(\\d{3})(\\d{3})(\\d{2})", "$1.$2.$3-$4");
        return "documento " + value.trim();
    }

    private String filename(String value) {
        if (value == null || value.isBlank()) throw invalid("file", "Informe o nome do arquivo.");
        String name = value.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        if (name.isEmpty() || !name.contains(".") || name.length() > 200 || name.chars().anyMatch(Character::isISOControl))
            throw invalid("file", "Nome de arquivo inválido.");
        return name;
    }

    private String contentType(String filename, String declared, byte[] content) {
        if (content == null || content.length == 0 || content.length > MAX_ATTACHMENT_BYTES)
            throw invalid("file", "O comprovante precisa ter até 10 MB.");
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        String expected = EXTENSIONS.get(extension);
        String type = declared == null ? "" : declared.toLowerCase(Locale.ROOT).split(";")[0].trim();
        if (expected == null || !expected.equals(type))
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorCode.VALIDATION_FAILED,
                    "Envie o comprovante em PDF, JPG ou PNG.", List.of(), "RECEIPT_ATTACHMENT_TYPE");
        boolean matches = switch (expected) {
            case "application/pdf" -> {
                try {
                    InvoiceAttachmentContentValidator.validate(InvoiceAttachmentType.PDF, content);
                    yield true;
                } catch (RuntimeException invalidPdf) {
                    yield false;
                }
            }
            case "image/jpeg" -> content.length > 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8 && (content[2] & 0xFF) == 0xFF;
            default -> content.length > 8 && (content[0] & 0xFF) == 0x89 && content[1] == 'P' && content[2] == 'N' && content[3] == 'G';
        };
        if (!matches) throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorCode.VALIDATION_FAILED,
                "O conteúdo do arquivo não é um PDF, JPG ou PNG válido.", List.of(), "RECEIPT_ATTACHMENT_TYPE");
        return expected;
    }

    private static String text(String value, String field, int max, boolean required) {
        String normalized = value == null ? null : value.replaceAll("\\s+", " ").trim();
        if (normalized == null || normalized.isEmpty()) {
            if (required) throw invalid(field, "Campo obrigatório.");
            return null;
        }
        if (normalized.length() > max) throw invalid(field, "Use no máximo " + max + " caracteres.");
        return normalized;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 não está disponível.", exception);
        }
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message, List.of(new FieldViolation(field, message)));
    }

    private static ApiException conflict(String reason, String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, List.of(), reason);
    }
}
