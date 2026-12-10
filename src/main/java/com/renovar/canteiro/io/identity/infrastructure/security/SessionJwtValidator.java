package com.renovar.canteiro.io.identity.infrastructure.security;

import com.renovar.canteiro.io.identity.application.AccessTokenIssuer;
import com.renovar.canteiro.io.identity.domain.RefreshTokenRepository;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Clock;
import java.util.UUID;

/**
 * Recusa access tokens cuja sessão de login terminou (logout, roubo detectado ou refresh vencido).
 * Sem isso o token continuaria aceito até os 15 minutos de validade depois de sair da conta.
 */
class SessionJwtValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error ENDED = new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN,
            "The session of this access token has ended.", null);

    private final RefreshTokenRepository refreshTokens;
    private final Clock clock;

    SessionJwtValidator(RefreshTokenRepository refreshTokens, Clock clock) {
        this.refreshTokens = refreshTokens;
        this.clock = clock;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        String claimed = token.getClaimAsString(AccessTokenIssuer.SESSION_CLAIM);
        if (claimed == null) return OAuth2TokenValidatorResult.failure(ENDED);
        UUID sessionId;
        try {
            sessionId = UUID.fromString(claimed);
        } catch (RuntimeException invalidSession) {
            return OAuth2TokenValidatorResult.failure(ENDED);
        }
        return refreshTokens.isSessionActive(sessionId, clock.instant())
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(ENDED);
    }
}
