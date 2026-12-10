package com.renovar.canteiro.io.identity.application;

import java.time.Duration;

public class LoginRateLimitException extends RuntimeException {
    private final long retryAfterSeconds;

    public LoginRateLimitException(Duration remaining) {
        super("Muitas tentativas de entrar. Aguarde alguns minutos e tente de novo.");
        retryAfterSeconds = Math.max(1, remaining.toSeconds() + (remaining.getNano() == 0 ? 0 : 1));
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
