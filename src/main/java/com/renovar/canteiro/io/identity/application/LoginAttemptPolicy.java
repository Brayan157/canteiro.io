package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.identity.domain.LoginAttemptRepository;
import com.renovar.canteiro.io.identity.domain.LoginAttemptRepository.Scope;
import com.renovar.canteiro.io.identity.domain.LoginAttemptRepository.State;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

@Component
@RequiredArgsConstructor
class LoginAttemptPolicy {
    private static final int ORIGIN_LIMIT = 30;
    private static final Duration ORIGIN_WINDOW = Duration.ofMinutes(1);
    private static final Duration ACCOUNT_WINDOW = Duration.ofMinutes(15);

    private final LoginAttemptRepository repository;
    private final TransactionTemplate transactions;
    private final Clock clock;

    void admitOrigin(String address) {
        String key = key(address);
        transactions.executeWithoutResult(status -> {
            State state = lock(Scope.ORIGIN, key, ORIGIN_WINDOW);
            if (state.attempts() >= ORIGIN_LIMIT) {
                throw new LoginRateLimitException(Duration.between(clock.instant(), state.expiresAt()));
            }
            repository.save(Scope.ORIGIN, key, new State(state.attempts() + 1, null, state.expiresAt()));
        });
    }

    State admitAccount(String key) {
        State state = lock(Scope.ACCOUNT, key, ACCOUNT_WINDOW);
        Instant now = clock.instant();
        if (state.blockedUntil() != null && state.blockedUntil().isAfter(now)) {
            throw new LoginRateLimitException(Duration.between(now, state.blockedUntil()));
        }
        return state;
    }

    void failure(String key, State state) {
        int attempts = Math.min(state.attempts() + 1, 7);
        Duration delay = switch (attempts) {
            case 5 -> Duration.ofMinutes(1);
            case 6 -> Duration.ofMinutes(5);
            case 7 -> Duration.ofMinutes(15);
            default -> Duration.ZERO;
        };
        Instant blockedUntil = delay.isZero() ? null : clock.instant().plus(delay);
        Instant expiresAt = blockedUntil == null ? state.expiresAt() : blockedUntil.plus(ACCOUNT_WINDOW);
        repository.save(Scope.ACCOUNT, key, new State(attempts, blockedUntil, expiresAt));
    }

    void success(String key) {
        repository.clear(Scope.ACCOUNT, key);
    }

    String key(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 não está disponível.", error);
        }
    }

    private State lock(Scope scope, String key, Duration window) {
        State current = repository.lock(scope, key, clock.instant());
        Instant now = clock.instant();
        return current.expiresAt().isAfter(now) ? current : new State(0, null, now.plus(window));
    }
}
