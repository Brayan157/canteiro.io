package com.renovar.canteiro.io.identity.application;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.net.URI;

@Validated
@ConfigurationProperties(prefix = "security.account-activation")
public record AccountActivationProperties(
        @NotNull Duration tokenTtl,
        String emailFrom,
        String frontendActivationUrl
) {
    public AccountActivationProperties {
        if (frontendActivationUrl == null || frontendActivationUrl.isBlank()) {
            throw new IllegalArgumentException("Configure o endereço do front para a ativação de conta.");
        }
        URI uri = URI.create(frontendActivationUrl);
        if (!uri.isAbsolute() || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("O endereço de ativação precisa ser uma URL HTTP(S) completa, sem #.");
        }
    }
}
