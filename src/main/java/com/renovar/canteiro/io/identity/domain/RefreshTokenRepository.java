package com.renovar.canteiro.io.identity.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository {

    RefreshToken save(RefreshToken refreshToken);

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    List<RefreshToken> findByUserId(UUID userId);

    /** Sessão viva = algum refresh token dela ainda não revogado nem vencido. */
    boolean isSessionActive(UUID sessionId, java.time.Instant instant);
}
