package com.renovar.canteiro.io.identity.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

@Getter
public final class RefreshToken {

    private final UUID id;
    private final UUID userId;
    private final UUID sessionId;
    private final String tokenHash;
    private final Instant expiresAt;
    private final boolean rememberAccess;
    private Instant revokedAt;
    private UUID replacedByTokenId;
    private final Instant createdAt;
    private final Instant updatedAt;

    private RefreshToken(
            UUID id,
            UUID userId,
            UUID sessionId,
            String tokenHash,
            Instant expiresAt,
            boolean rememberAccess,
            Instant revokedAt,
            UUID replacedByTokenId,
            Instant createdAt,
            Instant updatedAt
    ) {
        this.id = id;
        this.userId = userId;
        this.sessionId = sessionId;
        this.tokenHash = tokenHash;
        this.expiresAt = expiresAt;
        this.rememberAccess = rememberAccess;
        this.revokedAt = revokedAt;
        this.replacedByTokenId = replacedByTokenId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    /** {@code sessionId} identifica a entrada (login); renovações herdam a sessão do token trocado. */
    public static RefreshToken create(UUID userId, UUID sessionId, String tokenHash, Instant expiresAt, boolean rememberAccess) {
        return new RefreshToken(null, userId, sessionId, tokenHash, expiresAt, rememberAccess, null, null, null, null);
    }

    public static RefreshToken rehydrate(
            UUID id,
            UUID userId,
            UUID sessionId,
            String tokenHash,
            Instant expiresAt,
            boolean rememberAccess,
            Instant revokedAt,
            UUID replacedByTokenId,
            Instant createdAt,
            Instant updatedAt
    ) {
        return new RefreshToken(
                id,
                userId,
                sessionId,
                tokenHash,
                expiresAt,
                rememberAccess,
                revokedAt,
                replacedByTokenId,
                createdAt,
                updatedAt
        );
    }

    public boolean isUsableAt(Instant currentInstant) {
        return revokedAt == null && expiresAt.isAfter(currentInstant);
    }

    public void revoke(Instant currentInstant) {
        if (revokedAt == null) {
            revokedAt = currentInstant;
        }
    }

    public void replaceWith(UUID nextRefreshTokenId, Instant currentInstant) {
        if (!isUsableAt(currentInstant)) {
            throw new IllegalStateException("A sessão não pode ser renovada.");
        }
        revoke(currentInstant);
        replacedByTokenId = nextRefreshTokenId;
    }
}
