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
    private final LoginDevices devices;
    private final TransactionTemplate transactions;
    private final LoginAttemptPolicy loginAttempts;
    private final OwnerMfaService ownerMfa;
    private final com.renovar.canteiro.io.governance.application.SecurityAuditRecorder securityAudit;
    private String dummyPasswordHash;

    @PostConstruct
    void prepareDummyPasswordHash() {
        dummyPasswordHash = passwordHasher.hash("Dummy#Aa9-" + UUID.randomUUID());
    }

    public AuthenticationTokens login(LoginCommand command) {
        if (login(command, "internal") instanceof AuthenticationTokens session) return session;
        throw new InvalidAuthenticationException("Conclua a verificação em duas etapas.");
    }

    public LoginResult login(LoginCommand command, String remoteAddress) {
        loginAttempts.admitOrigin(remoteAddress);
        String email = command.email().trim().toLowerCase(Locale.ROOT);
        // Backoff por conta + IP: quem erra a senha de outro IP não bloqueia o dono legítimo.
        // A origem continua limitada separadamente (admitOrigin), o que contém força bruta distribuída por IP.
        String key = loginAttempts.key(email + "|" + remoteAddress);
        LoginResult tokens;
        try {
            tokens = transactions.execute(status -> authenticate(command, email, key));
        } catch (LoginRateLimitException limited) {
            securityAudit.recordLoginFailureAsync(email, "RATE_LIMITED", remoteAddress);
            throw limited;
        }
        if (tokens == null) {
            securityAudit.recordLoginFailureAsync(email, "INVALID_CREDENTIALS", remoteAddress);
            throw new InvalidAuthenticationException("E-mail ou senha incorretos.");
        }
        if (tokens instanceof MfaChallengeResponse) return tokens;
        userRepository.findByEmail(email).ifPresent(user -> securityAudit.recordForUser(user.getId(),
                com.renovar.canteiro.io.governance.domain.AuditAction.LOGIN, java.util.Map.of("ip", String.valueOf(remoteAddress))));
        return tokens;
    }

    public AuthenticationTokens verifyMfa(String challengeToken, String code, String remoteAddress) {
        loginAttempts.admitOrigin(remoteAddress);
        AuthenticationTokens tokens = transactions.execute(status -> {
            var result = ownerMfa.check(challengeToken, code);
            return result == null ? null : issueTokens(result.user(), result.remember(), UUID.randomUUID());
        });
        if (tokens == null) throw new InvalidAuthenticationException("Código inválido ou verificação expirada.");
        return tokens;
    }

    private LoginResult authenticate(LoginCommand command, String email, String key) {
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
        var challenge = ownerMfa.beginIfOwner(user, command.rememberAccess());
        if (challenge != null) return challenge;
        UUID session = UUID.randomUUID();
        devices.register(user, session);
        return issueTokens(user, command.rememberAccess(), session);
    }

    /** Abas concorrentes podem trocar o mesmo token quase ao mesmo tempo; nesse intervalo o reuso só é recusado. */
    static final java.time.Duration REUSE_GRACE = java.time.Duration.ofSeconds(10);

    // A revogação da família precisa persistir mesmo com a resposta 401.
    @Transactional(noRollbackFor = InvalidAuthenticationException.class)
    public AuthenticationTokens refresh(RefreshSessionCommand command) {
        Instant currentInstant = clock.instant();
        String hash = refreshTokenHasher.hash(command.refreshToken());
        devices.lockRefresh(hash);
        RefreshToken presented = refreshTokenRepository.findByTokenHash(hash)
                .orElseThrow(() -> new InvalidAuthenticationException("Sua sessão expirou. Entre novamente."));
        if (!presented.isUsableAt(currentInstant)) {
            if (presented.getReplacedByTokenId() != null && presented.getRevokedAt() != null
                    && presented.getRevokedAt().plus(REUSE_GRACE).isBefore(currentInstant)) {
                revokeFamily(presented, currentInstant);
            }
            throw new InvalidAuthenticationException("Sua sessão expirou. Entre novamente.");
        }
        RefreshToken currentRefreshToken = presented;
        User user = userRepository.findById(currentRefreshToken.getUserId())
                .filter(this::isActiveWithPassword)
                .orElseThrow(() -> new InvalidAuthenticationException("Sua sessão expirou. Entre novamente."));

        AuthenticationTokens authenticationTokens = issueTokens(user, currentRefreshToken.isRememberAccess(), currentRefreshToken.getSessionId());
        RefreshToken replacement = refreshTokenRepository.findByTokenHash(refreshTokenHasher.hash(authenticationTokens.refreshToken()))
                .orElseThrow(() -> new IllegalStateException("A nova sessão não existe."));
        currentRefreshToken.replaceWith(replacement.getId(), currentInstant);
        refreshTokenRepository.save(currentRefreshToken);
        return authenticationTokens;
    }

    @Transactional
    public void logout(LogoutCommand command) {
        refreshTokenRepository.findByTokenHash(refreshTokenHasher.hash(command.refreshToken()))
                .ifPresent(refreshToken -> {
                    boolean active = refreshToken.getRevokedAt() == null;
                    refreshToken.revoke(clock.instant());
                    refreshTokenRepository.save(refreshToken);
                    if (active) {
                        securityAudit.recordForUser(refreshToken.getUserId(), com.renovar.canteiro.io.governance.domain.AuditAction.LOGOUT, java.util.Map.of());
                    }
                });
    }

    private AuthenticationTokens issueTokens(User user, boolean rememberAccess, java.util.UUID sessionId) {
        String rawRefreshToken = refreshTokenGenerator.generate();
        Instant currentInstant = clock.instant();
        refreshTokenRepository.save(RefreshToken.create(
                user.getId(),
                sessionId,
                refreshTokenHasher.hash(rawRefreshToken),
                currentInstant.plus(authenticationProperties.refreshTokenTtl()),
                rememberAccess
        ));
        return new AuthenticationTokens(
                accessTokenIssuer.issue(user, sessionId),
                rawRefreshToken,
                authenticationProperties.accessTokenTtl().toSeconds(),
                authenticationProperties.refreshTokenTtl().toSeconds(),
                rememberAccess
        );
    }

    /**
     * Reuso de um refresh token já trocado indica roubo: revoga todos os tokens emitidos a partir dele
     * (a família da sessão), derrubando também a sessão que o atacante ou o usuário obteve na troca.
     */
    private void revokeFamily(RefreshToken reused, Instant currentInstant) {
        java.util.Map<UUID, RefreshToken> byId = new java.util.HashMap<>();
        refreshTokenRepository.findByUserId(reused.getUserId()).forEach(token -> byId.put(token.getId(), token));
        java.util.Set<UUID> visited = new java.util.HashSet<>();
        UUID next = reused.getReplacedByTokenId();
        while (next != null && visited.add(next)) {
            RefreshToken descendant = byId.get(next);
            if (descendant == null) break;
            if (descendant.getRevokedAt() == null) {
                descendant.revoke(currentInstant);
                refreshTokenRepository.save(descendant);
            }
            next = descendant.getReplacedByTokenId();
        }
    }

    private boolean isActiveWithPassword(User user) {
        return user.getStatus() == UserStatus.ACTIVE && user.getPasswordHash() != null;
    }
}
