package com.renovar.canteiro.io.payables.domain;

import java.util.Locale;

public final class PayableCatalogValues {
    private PayableCatalogValues() { }
    public static String text(String value, int maximum, boolean required) {
        String result=value==null||value.isBlank()?null:value.trim();
        if(required&&result==null||result!=null&&result.length()>maximum) throw new IllegalArgumentException("Texto com tamanho inválido.");
        return result;
    }
    public static String document(String value) {
        if(value==null||value.isBlank())return null;
        if(value.length()>80||!value.matches("[A-Za-z0-9 ./\\-]+"))throw new IllegalArgumentException("O documento do fornecedor só aceita letras, números e separadores.");
        String result=value.replaceAll("[^A-Za-z0-9]","").toUpperCase(Locale.ROOT);
        if(result.isEmpty()||result.length()>50)throw new IllegalArgumentException("O documento do fornecedor tem tamanho inválido.");
        return result;
    }
    /** Problema do documento já normalizado, ou null. Com 11 dígitos é CPF, com 14 posições é CNPJ; o resto é documento estrangeiro. */
    public static String documentProblem(String document) {
        if(document==null)return null;
        if(document.matches("\\d{11}")&&!BrazilianTaxId.isValidCpf(document))return "CPF inválido. Confira os números.";
        if(document.matches("[A-Z0-9]{12}\\d{2}")&&!BrazilianTaxId.isValidCnpj(document))return "CNPJ inválido. Confira os números.";
        return null;
    }
    public static String code(String value) {
        String result=text(value,50,true).toUpperCase(Locale.ROOT);
        if(!result.matches("[A-Z0-9][A-Z0-9_-]{0,49}"))throw new IllegalArgumentException("O código da categoria só aceita letras, números, _ e -.");
        return result;
    }
}
