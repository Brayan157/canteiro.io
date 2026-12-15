package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.shared.domain.CurrencyCode;

import java.time.LocalDate;
import java.util.List;

/**
 * Safe review of a pending payable creation, so the approver sees where the expense goes, who is paid, and every
 * proposed title with its due date and amount before deciding. Names are null when the record is no longer readable.
 */
public record PayableApprovalReview(String financialScope, String workName, String contractName, String supplierName,
                                    CurrencyCode currency, String totalAmount, List<Title> titles) {

    public record Title(String reference, LocalDate dueOn, String amount) {
    }
}
