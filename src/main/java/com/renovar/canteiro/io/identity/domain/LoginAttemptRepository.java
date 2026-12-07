package com.renovar.canteiro.io.identity.domain;

import java.time.Instant;

public interface LoginAttemptRepository {
    enum Scope { ACCOUNT, ORIGIN }

    record State(int attempts, Instant blockedUntil, Instant expiresAt) { }

    State lock(Scope scope, String subjectHash, Instant now);

    void save(Scope scope, String subjectHash, State state);

    void clear(Scope scope, String subjectHash);
}
