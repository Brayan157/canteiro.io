package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.shared.domain.CurrencyCode;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record BillingApprovalReview(UUID contractId, String contractName, String contractReference,
                                    CurrencyCode currency, LocalDate dueOn, String proposedAmount,
                                    List<Service> services) {
    public record Service(UUID serviceId, String serviceName, String proposedAmount) { }
}
