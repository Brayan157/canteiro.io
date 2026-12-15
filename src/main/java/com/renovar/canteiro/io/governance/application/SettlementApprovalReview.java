package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.shared.domain.CurrencyCode;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Safe review of a pending receivable request (settlement, reversal and similar), so the approver sees which title,
 * contract, amount and date they are deciding on. Amount, date and method are absent when the proposal has none.
 */
public record SettlementApprovalReview(UUID receivableId, String receivableReference, UUID contractId,
                                       String contractName, String contractReference, CurrencyCode currency,
                                       String amount, LocalDate receivedOn, String paymentMethod) {
}
