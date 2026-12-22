package com.renovar.canteiro.io.notifications.application;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Set;
import java.util.UUID;

/** Empresas com os avisos ligados: vazio desliga, {@code *} liga para todas, ou IDs separados por vírgula. */
@ConfigurationProperties(prefix = "notifications.user-notices")
public record UserNoticeProperties(Set<String> companies, String appUrl) {
    public UserNoticeProperties {
        companies = companies == null ? Set.of() : Set.copyOf(companies);
    }

    public boolean enabledFor(UUID companyId) {
        return companies.contains("*") || companies.contains(companyId.toString());
    }
}
