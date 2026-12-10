package com.renovar.canteiro.io.identity.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

@Getter
public final class User {

    private final UUID id;
    private final String email;
    private final UserType userType;
    private UserStatus status;
    private String passwordHash;
    private Instant passwordChangedAt;
    private Instant activatedAt;
    private String displayName;
    private final Instant createdAt;
    private final Instant updatedAt;

    private User(
            UUID id,
            String email,
            UserType userType,
            UserStatus status,
            String passwordHash,
            Instant passwordChangedAt,
            Instant activatedAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        this.id = id;
        this.email = email;
        this.userType = userType;
        this.status = status;
        this.passwordHash = passwordHash;
        this.passwordChangedAt = passwordChangedAt;
        this.activatedAt = activatedAt;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static User create(String email, UserType userType) {
        return new User(null, email, userType, UserStatus.PENDING_ACTIVATION, null, null, null, null, null);
    }

    public static User rehydrate(
            UUID id,
            String email,
            UserType userType,
            UserStatus status,
            String passwordHash,
            Instant passwordChangedAt,
            Instant activatedAt,
            Instant createdAt,
            Instant updatedAt
    ) {
        return new User(id, email, userType, status, passwordHash, passwordChangedAt, activatedAt, createdAt, updatedAt);
    }

    public void activate(String passwordHash, Instant activatedAt) {
        if (status != UserStatus.PENDING_ACTIVATION) {
            throw new IllegalStateException("Esta conta já foi ativada.");
        }
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("Informe a senha para ativar a conta.");
        }

        this.passwordHash = passwordHash;
        this.passwordChangedAt = activatedAt;
        this.activatedAt = activatedAt;
        this.status = UserStatus.ACTIVE;
    }

    public void changePassword(String passwordHash, Instant changedAt) {
        if (status != UserStatus.ACTIVE) {
            throw new IllegalStateException("Só usuários ativos podem trocar a senha.");
        }
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("Informe a senha.");
        }

        this.passwordHash = passwordHash;
        this.passwordChangedAt = changedAt;
    }

    /**
     * Reativa um usuário desativado. Quem já tinha senha volta ativo; quem nunca ativou a conta volta a
     * aguardar ativação (precisa de um novo convite).
     */
    public static final int MAX_DISPLAY_NAME = 120;

    /** Nome de exibição; nunca o e-mail. Nulo ou vazio apaga. */
    public void rename(String name) {
        String clean = name == null ? "" : name.strip().replaceAll("\\s+", " ");
        if (clean.isEmpty()) { this.displayName = null; return; }
        if (clean.length() < 2 || clean.length() > MAX_DISPLAY_NAME || clean.contains("@")) {
            throw new IllegalArgumentException("Informe um nome de 2 a 120 caracteres, sem e-mail.");
        }
        this.displayName = clean;
    }

    public void reactivate() {
        if (status != UserStatus.INACTIVE) {
            throw new IllegalStateException("Só usuários inativos podem ser reativados.");
        }
        this.status = passwordHash == null ? UserStatus.PENDING_ACTIVATION : UserStatus.ACTIVE;
    }

    public void deactivate() {
        if (status != UserStatus.ACTIVE && status != UserStatus.PENDING_ACTIVATION) {
            throw new IllegalStateException("Só usuários ativos ou pendentes podem ser desativados.");
        }
        this.status = UserStatus.INACTIVE;
    }
}
