package com.renovar.canteiro.io.payables.domain;

import java.util.Set;

/** Instructions provided by the company, never a payment order or verified beneficiary. */
public record PayablePaymentContent(PayablePaymentInstructionType type, String digitableLine, String barcode,
        String pixKeyType, String pixKey, String pixCopyPaste, String bankCode, String bankName,
        String branch, String branchCheckDigit, String accountNumber, String accountCheckDigit,
        String accountType, String holderName) {
    public PayablePaymentContent {
        if(type==null)throw new IllegalArgumentException("Informe a forma de pagamento.");
        digitableLine=text(digitableLine,48);barcode=text(barcode,44);
        pixKeyType=text(pixKeyType,20);pixKey=text(pixKey,254);pixCopyPaste=text(pixCopyPaste,1024);
        bankCode=text(bankCode,8);bankName=text(bankName,120);branch=text(branch,20);branchCheckDigit=text(branchCheckDigit,5);
        accountNumber=text(accountNumber,30);accountCheckDigit=text(accountCheckDigit,5);
        accountType=text(accountType,20);holderName=text(holderName,160);
        switch(type){
            case BOLETO -> {
                if(digitableLine!=null&&barcode!=null)invalid("Informe a linha digitável ou o código de barras, não os dois.");
                if(digitableLine!=null&&!digitableLine.matches("[0-9]{47,48}"))invalid("digitableLine must contain 47 or 48 digits");
                if(barcode!=null&&!barcode.matches("[0-9]{44}"))invalid("barcode must contain 44 digits");
                absent(pixKeyType,pixKey,pixCopyPaste,bankCode,bankName,branch,branchCheckDigit,accountNumber,accountCheckDigit,accountType,holderName);
            }
            case PIX -> {
                if((pixKey==null)==(pixCopyPaste==null))invalid("Provide either pixKey or pixCopyPaste");
                if(pixKey!=null){
                    if(pixKeyType==null||!Set.of("CPF","CNPJ","EMAIL","PHONE","RANDOM").contains(pixKeyType))invalid("Informe um tipo de chave Pix válido.");
                    if("CPF".equals(pixKeyType)&&!pixKey.matches("[0-9]{11}"))invalid("A chave Pix de CPF precisa ter 11 dígitos.");
                    if("CNPJ".equals(pixKeyType)&&!pixKey.matches("[0-9]{14}"))invalid("A chave Pix de CNPJ precisa ter 14 dígitos.");
                    if("PHONE".equals(pixKeyType)&&!pixKey.matches("\\+[1-9][0-9]{7,14}"))invalid("A chave Pix de telefone precisa estar no formato +5511999999999.");
                    if("RANDOM".equals(pixKeyType))try{java.util.UUID.fromString(pixKey);}catch(IllegalArgumentException e){invalid("Chave Pix aleatória inválida.");}
                    if("EMAIL".equals(pixKeyType))try{new jakarta.mail.internet.InternetAddress(pixKey,true).validate();}catch(jakarta.mail.internet.AddressException e){invalid("Chave Pix de e-mail inválida.");}
                }else if(pixKeyType!=null)invalid("pixKeyType requires pixKey");
                absent(digitableLine,barcode,bankCode,bankName,branch,branchCheckDigit,accountNumber,accountCheckDigit,accountType,holderName);
            }
            case BANK_TRANSFER -> {
                if((bankCode==null&&bankName==null)||branch==null||accountNumber==null||holderName==null
                        ||accountType==null||!Set.of("CHECKING","SAVINGS","PAYMENT").contains(accountType))
                    invalid("Informe banco, agência, conta, tipo de conta e titular.");
                absent(digitableLine,barcode,pixKeyType,pixKey,pixCopyPaste);
            }
        }
    }
    private static String text(String value,int max){return PayableCatalogValues.text(value,max,false);}
    private static void absent(String... values){for(String value:values)if(value!=null)invalid("Preencha só os campos da forma de pagamento escolhida.");}
    private static void invalid(String message){throw new IllegalArgumentException(message);}
    @Override public String toString(){return "PayablePaymentContent[type="+type+", redacted]";}
}
