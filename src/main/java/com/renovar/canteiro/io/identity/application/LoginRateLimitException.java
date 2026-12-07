package com.renovar.canteiro.io.identity.application;

import java.time.Duration;

public class LoginRateLimitException extends RuntimeException {
    private final long retryAfterSeconds;

    public LoginRateLimitException(Duration remaining) {
        super("Too many login attempts. Try again later.");
        retryAfterSeconds = Math.max(1, remaining.toSeconds() + (remaining.getNano() == 0 ? 0 : 1));
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
