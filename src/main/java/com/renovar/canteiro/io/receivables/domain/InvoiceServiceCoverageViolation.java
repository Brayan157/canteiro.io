package com.renovar.canteiro.io.receivables.domain;

public final class InvoiceServiceCoverageViolation extends IllegalStateException {
    private final String reason;
    public InvoiceServiceCoverageViolation(String reason){
        super(message(reason));this.reason=reason;
    }
    public String reason(){return reason;}
    private static String message(String reason){
        return switch(reason){
            case "INVOICE_DOCUMENT_TOTAL_MISMATCH" -> "Confirmed document amount differs from the whole selected service groups";
            case "INVOICE_CONTRACT_DISCOUNT_ALREADY_APPORTIONED" ->
                    "O desconto do contrato já está rateado nos serviços da cobrança; informe apenas os serviços pelo valor líquido.";
            default -> "Invoice documentation requires complete, proven service groups of the billing installment";
        };
    }
}
