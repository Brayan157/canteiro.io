package com.renovar.canteiro.io.receivables.domain;

import java.util.Optional;
import java.util.UUID;

public interface ReceivableRepository {
    /** Títulos vencidos até a data, com saldo em aberto comprovado, para o painel de inadimplência. */
    void scanOverdueBalances(UUID companyId, java.time.LocalDate today, java.util.function.Consumer<OverdueBalance> consumer);

    record OverdueBalance(UUID receivableId, String reference, UUID contractId, String contractName, UUID workId, String workName,
                          UUID payerCustomerId, String payerName, com.renovar.canteiro.io.shared.domain.CurrencyCode currency,
                          java.time.LocalDate dueOn, java.math.BigDecimal outstandingAmount) { }

    void scanCurrentDueBalances(UUID companyId, UUID workId, java.time.LocalDate dueThrough,
                                java.util.function.Consumer<DueBalance> consumer);

    record DueBalance(com.renovar.canteiro.io.shared.domain.CurrencyCode currency, java.time.LocalDate dueOn,
                      java.math.BigDecimal outstandingAmount) { }

    org.springframework.data.domain.Page<ReceivableReadProjection> findByCompanyId(
            UUID companyId, ReceivableFilter filter, org.springframework.data.domain.Pageable pageable);

    /** Close within the caller's read transaction. */
    java.util.stream.Stream<ReceivableReadProjection> streamOutstanding(UUID companyId, UUID contractId);

    java.util.Map<UUID, ReceivableFinancialPosition> originalPositionsForContract(UUID companyId, UUID contractId);

    Optional<ReceivableReadProjection> findReadByIdAndCompanyId(UUID id, UUID companyId);

    java.util.Map<UUID, ReceivableFinancialPosition> findOriginalPositionsByBillingInstallmentIdsAndCompanyId(
            java.util.List<UUID> installmentIds, UUID companyId);

    Receivable save(Receivable receivable);

    Optional<Receivable> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<Receivable> findByIdAndCompanyIdWithSettlementLock(UUID id, UUID companyId);

    Optional<Receivable> findByIdAndCompanyIdWithCancellationCheckLock(UUID id, UUID companyId);

    Receivable updateStatus(Receivable receivable);

    Optional<Receivable> findByBillingInstallmentIdAndCompanyId(UUID billingInstallmentId, UUID companyId);
    Receivable saveRenegotiated(Receivable receivable, UUID sourceReceivableId);
    java.util.List<Receivable> findAllByBillingInstallmentIdAndCompanyId(UUID installmentId, UUID companyId);
    java.util.List<Receivable> findRenegotiatedChildren(UUID sourceReceivableId, UUID companyId);

    java.util.Optional<ReceivablePayerTarget> findPayerTarget(java.util.UUID companyId, java.util.UUID receivableId);

    /** Títulos ativos ligados à NF pelos itens da NF e parcelas de faturamento. */
    java.util.List<ReceivablePayerTarget> findPayerTargetsByInvoice(java.util.UUID companyId, java.util.UUID invoiceId);

    void updatePayer(java.util.UUID companyId, java.util.UUID receivableId, java.util.UUID payerCustomerId, String payerSource);
}
