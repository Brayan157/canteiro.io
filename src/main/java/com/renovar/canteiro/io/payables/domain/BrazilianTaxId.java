package com.renovar.canteiro.io.payables.domain;

/** Confere os dígitos de CPF e de CNPJ (inclusive o CNPJ com letras). Recebe o documento já sem pontuação. */
final class BrazilianTaxId {

    private BrazilianTaxId() {
    }

    static boolean isValidCpf(String value) {
        return value.matches("\\d{11}") && !repeated(value)
                && digit(value, 9, 11) == value.charAt(9) - '0' && digit(value, 10, 11) == value.charAt(10) - '0';
    }

    static boolean isValidCnpj(String value) {
        return value.matches("[A-Z0-9]{12}\\d{2}") && !repeated(value)
                && digit(value, 12, 9) == value.charAt(12) - '0' && digit(value, 13, 9) == value.charAt(13) - '0';
    }

    /** Módulo 11 com pesos a partir de 2, da direita para a esquerda, voltando a 2 depois do peso máximo. */
    private static int digit(String value, int length, int maximumWeight) {
        int sum = 0;
        int weight = 2;
        for (int index = length - 1; index >= 0; index--) {
            sum += (value.charAt(index) - '0') * weight;
            weight = weight == maximumWeight ? 2 : weight + 1;
        }
        int remainder = sum % 11;
        return remainder < 2 ? 0 : 11 - remainder;
    }

    private static boolean repeated(String value) {
        return value.chars().distinct().count() == 1;
    }
}
