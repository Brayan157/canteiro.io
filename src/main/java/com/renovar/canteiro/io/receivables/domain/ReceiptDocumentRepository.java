package com.renovar.canteiro.io.receivables.domain;

import com.renovar.canteiro.io.shared.domain.CurrencyCode;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Conta de destino, comprovantes e dados do recibo de um recebimento. */
public interface ReceiptDocumentRepository {

    List<BankAccount> bankAccounts(UUID companyId, boolean includeInactive);

    Optional<BankAccount> bankAccount(UUID companyId, UUID bankAccountId);

    void insertBankAccount(BankAccount account);

    boolean deactivateBankAccount(UUID companyId, UUID bankAccountId, Instant at);

    void linkDestination(UUID companyId, UUID settlementId, UUID bankAccountId);

    Map<UUID, BankAccount> destinations(UUID companyId, Collection<UUID> settlementIds);

    void insertAttachment(Attachment attachment);

    List<Attachment> attachments(UUID companyId, Collection<UUID> settlementIds);

    Optional<Attachment> attachment(UUID companyId, UUID settlementId, UUID attachmentId);

    int countAttachments(UUID companyId, UUID settlementId);

    Optional<ReceiptData> receiptData(UUID companyId, UUID settlementId);

    record BankAccount(UUID id, UUID companyId, String label, String bankName, String branch, String accountNumber,
                       boolean active, Instant createdAt) {
        public String description() {
            StringBuilder value = new StringBuilder(label);
            if (bankName != null) value.append(" · ").append(bankName);
            if (branch != null) value.append(" · ag. ").append(branch);
            if (accountNumber != null) value.append(" · c/c ").append(accountNumber);
            return value.toString();
        }
    }

    record Attachment(UUID id, UUID companyId, UUID settlementId, String originalFilename, String contentType,
                      int contentSize, String sha256, String storageKey, UUID uploadedBy, Instant createdAt) { }

    record ReceiptData(UUID settlementId, UUID receivableId, String receivableReference, LocalDate receivedOn,
                       BigDecimal amount, ReceivableSettlementEntryType entryType, ReceivableSettlementStatus status,
                       ReceivableSettlementPaymentMethod paymentMethod, String note, boolean reversed,
                       CurrencyCode currency, String contractName, String workName,
                       String companyName, String companyDocument, String payerName, String payerDocument,
                       BankAccount destination) { }
}
