package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.identity.domain.RefreshToken;
import com.renovar.canteiro.io.identity.domain.RefreshTokenRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserStatus;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthenticationService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordHasher passwordHasher;
    private final AccessTokenIssuer accessTokenIssuer;
    private final RefreshTokenGenerator refreshTokenGenerator;
    private final RefreshTokenHasher refreshTokenHasher;
    private final AuthenticationProperties authenticationProperties;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final LoginAttemptPolicy loginAttempts;
    private String dummyPasswordHash;

    @PostConstruct
    void prepareDummyPasswordHash() {
        dummyPasswordHash = passwordHasher.hash("Dummy#Aa9-" + UUID.randomUUID());
    }

    public AuthenticationTokens login(LoginCommand command) {
        return login(command, "internal");
    }

    public AuthenticationTokens login(LoginCommand command, String remoteAddress) {
        loginAttempts.admitOrigin(remoteAddress);
        String email = command.email().trim().toLowerCase(Locale.ROOT);
        String key = loginAttempts.key(email);
        AuthenticationTokens tokens = transactions.execute(status -> authenticate(command, email, key));
        if (tokens == null) {
            throw new InvalidAuthenticationException("Invalid email or password");
        }
        return tokens;
    }

    private AuthenticationTokens authenticate(LoginCommand command, String email, String key) {
        var state = loginAttempts.admitAccount(key);
        User user = userRepository.findByEmail(email).filter(this::isActiveWithPassword).orElse(null);
        // Match a BCrypt hash even for absent accounts and overlong passwords.
        boolean admissible = command.password().getBytes(StandardCharsets.UTF_8).length <= 72;
        String hash = user == null || !admissible ? dummyPasswordHash : user.getPasswordHash();
        boolean matches = passwordHasher.matches(admissible ? command.password() : "Invalid long password", hash);
        if (user == null || !admissible || !matches) {
            loginAttempts.failure(key, state);
            return null;
        }
        loginAttempts.success(key);
        return issueTokens(user, command.rememberAccess());
    }

    @Transactional
    public AuthenticationTokens refresh(RefreshSessionCommand command) {
        Instant currentInstant = clock.instant();
        RefreshToken currentRefreshToken = refreshTokenRepository.findByTokenHash(refreshTokenHasher.hash(command.refreshToken()))
                .filter(refreshToken -> refreshToken.isUsableAt(currentInstant))
                .orElseThrow(() -> new InvalidAuthenticationException("Refresh token is invalid or expired"));
        User user = userRepository.findById(currentRefreshToken.getUserId())
                .filter(this::isActiveWithPassword)
                .orElseThrow(() -> new InvalidAuthenticationException("Refresh token is invalid or expired"));

        AuthenticationTokens authenticationTokens = issueTokens(user, currentRefreshToken.isRememberAccess());
        RefreshToken replacement = refreshTokenRepository.findByTokenHash(refreshTokenHasher.hash(authenticationTokens.refreshToken()))
                .orElseThrow(() -> new IllegalStateException("Replacement refresh token must exist"));
        currentRefreshToken.replaceWith(replacement.getId(), currentInstant);
        refreshTokenRepository.save(currentRefreshToken);
        return authenticationTokens;
    }

    @Transactional
    public void logout(LogoutCommand command) {
        refreshTokenRepository.findByTokenHash(refreshTokenHasher.hash(command.refreshToken()))
                .ifPresent(refreshToken -> {
                    refreshToken.revoke(clock.instant());
                    refreshTokenRepository.save(refreshToken);
                });
    }

    private AuthenticationTokens issueTokens(User user, boolean rememberAccess) {
        String rawRefreshToken = refreshTokenGenerator.generate();
        Instant currentInstant = clock.instant();
        refreshTokenRepository.save(RefreshToken.create(
                user.getId(),
                refreshTokenHasher.hash(rawRefreshToken),
                currentInstant.plus(authenticationProperties.refreshTokenTtl()),
                rememberAccess
        ));
        return new AuthenticationTokens(
                accessTokenIssuer.issue(user),
                rawRefreshToken,
                authenticationProperties.accessTokenTtl().toSeconds(),
                authenticationProperties.refreshTokenTtl().toSeconds(),
                rememberAccess
        );
    }

    private boolean isActiveWithPassword(User user) {
        return user.getStatus() == UserStatus.ACTIVE && user.getPasswordHash() != null;
    }
}
