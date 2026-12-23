package com.renovar.canteiro.io.shared.api.error;

import org.springframework.http.HttpStatus;

import java.util.regex.Pattern;

/** Regras internas do domínio escrevem em inglês; quem usa o sistema recebe uma orientação em português. */
final class UserFacingDetail {
    private static final Pattern ENGLISH = Pattern.compile(
            "\\b(is|are|was|were|must|cannot|not|the|with|of|by|has|have|requires?|required|changed|exceeds?|invalid|already|does|only|should|without)\\b",
            Pattern.CASE_INSENSITIVE);

    private UserFacingDetail() {
    }

    static boolean technical(String detail) {
        return detail == null || detail.isBlank() || ENGLISH.matcher(detail).find();
    }

    static String of(HttpStatus status, String detail) {
        if (!technical(detail)) {
            return detail;
        }
        return switch (status) {
            case NOT_FOUND -> "Registro não encontrado.";
            case CONFLICT -> "O registro mudou ou não permite esta operação agora. Recarregue a página e confira.";
            case FORBIDDEN -> "Acesso negado.";
            default -> "Confira os dados informados e tente de novo.";
        };
    }
}
