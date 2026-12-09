package com.renovar.canteiro.io.identity.infrastructure.security;

import com.renovar.canteiro.io.identity.application.CredentialVersion;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** Recusa access tokens emitidos antes da última troca/redefinição de senha do usuário. */
class CredentialVersionJwtValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error STALE = new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN,
            "The access token was issued before the current credentials.", null);

    private final UserRepository users;

    CredentialVersionJwtValidator(UserRepository users) {
        this.users = users;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        String claimed = token.getClaimAsString(CredentialVersion.CLAIM);
        if (claimed == null) return OAuth2TokenValidatorResult.failure(STALE);
        UUID userId;
        try {
            userId = UUID.fromString(token.getSubject());
        } catch (RuntimeException invalidSubject) {
            return OAuth2TokenValidatorResult.failure(STALE);
        }
        boolean current = users.findById(userId)
                .map(user -> CredentialVersion.of(user).equals(claimed))
                .orElse(false);
        return current ? OAuth2TokenValidatorResult.success() : OAuth2TokenValidatorResult.failure(STALE);
    }
}
