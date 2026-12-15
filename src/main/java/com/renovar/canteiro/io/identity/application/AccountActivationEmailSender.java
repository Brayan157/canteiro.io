package com.renovar.canteiro.io.identity.application;

import java.time.Instant;

public interface AccountActivationEmailSender {

    void send(String email, String rawActivationToken, Instant expiresAt);

    /** Invitation sent by a company; the email names the company and who invited, when known. */
    default void send(String email, String rawActivationToken, Instant expiresAt, Invitation invitation) {
        send(email, rawActivationToken, expiresAt);
    }

    record Invitation(String companyName, String inviterName) {
    }
}
