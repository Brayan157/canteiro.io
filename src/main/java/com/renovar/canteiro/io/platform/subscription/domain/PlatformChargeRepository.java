package com.renovar.canteiro.io.platform.subscription.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PlatformChargeRepository {

    void lockIdempotencyKey(PaymentGatewayProviderCode provider, String idempotencyKey);

    PlatformCharge save(PlatformCharge charge);

    Optional<PlatformCharge> findById(UUID id);

    Page<PlatformCharge> findForAdministration(
            UUID companyId, PlatformChargeStatus status, LocalDate today, Pageable pageable
    );

    Optional<PlatformCharge> findByIdForUpdate(UUID id);

    Optional<PlatformCharge> findByProviderAndIdempotencyKey(
            PaymentGatewayProviderCode provider,
            String idempotencyKey
    );

    Optional<PlatformCharge> findByProviderAndExternalChargeId(
            PaymentGatewayProviderCode provider,
            String externalChargeId
    );

    Optional<PlatformCharge> findByProviderAndExternalChargeIdForUpdate(
            PaymentGatewayProviderCode provider, String externalChargeId
    );

    List<PlatformCharge> findReconciliationCandidates(int limit);

    List<PlatformCharge> findOutstandingByCompanyId(UUID companyId);

    List<PlatformCharge> findOutstandingByCompanyIdForDunning(UUID companyId);

    List<PlatformCharge> findAllOutstanding();

    List<UUID> findCompanyIdsWithOutstandingCharges();
}
