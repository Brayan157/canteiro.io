package com.renovar.canteiro.io.identity.domain;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {

    private static final int MINIMUM_LENGTH = 12;
    private static final int MAXIMUM_BCRYPT_BYTES = 72;

    private PasswordPolicy() {
    }

    public static void validate(String rawPassword) {
        if (rawPassword == null || rawPassword.length() < MINIMUM_LENGTH) {
            throw new PasswordPolicyViolationException("A senha deve ter pelo menos 12 caracteres");
        }
        if (rawPassword.getBytes(StandardCharsets.UTF_8).length > MAXIMUM_BCRYPT_BYTES) {
            throw new PasswordPolicyViolationException("A senha deve ter no máximo 72 bytes em UTF-8");
        }
        if (rawPassword.chars().noneMatch(Character::isUpperCase)) {
            throw new PasswordPolicyViolationException("A senha deve conter uma letra maiúscula");
        }
        if (rawPassword.chars().noneMatch(Character::isLowerCase)) {
            throw new PasswordPolicyViolationException("A senha deve conter uma letra minúscula");
        }
        if (rawPassword.chars().noneMatch(Character::isDigit)) {
            throw new PasswordPolicyViolationException("A senha deve conter um número");
        }
        if (rawPassword.chars().allMatch(character -> Character.isLetterOrDigit(character))) {
            throw new PasswordPolicyViolationException("A senha deve conter um símbolo");
        }
    }
}
