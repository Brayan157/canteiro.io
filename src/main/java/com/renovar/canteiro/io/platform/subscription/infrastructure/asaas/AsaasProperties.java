package com.renovar.canteiro.io.platform.subscription.infrastructure.asaas;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;

@ConfigurationProperties(prefix = "integrations.asaas")
public record AsaasProperties(
        String environment,
        String baseUrl,
        String apiKey,
        String webhookToken,
        String userAgent,
        ZoneId webhookZone
) {

    public AsaasProperties {
        String prefix = switch (environment) {
            case "SANDBOX" -> "$aact_hmlg_";
            case "PRODUCTION" -> "$aact_prod_";
            case null, default -> throw new IllegalArgumentException("Configure ASAAS_ENVIRONMENT como SANDBOX ou PRODUCTION.");
        };
        String expectedUrl = "SANDBOX".equals(environment)
                ? "https://api-sandbox.asaas.com/v3" : "https://api.asaas.com/v3";
        if (!expectedUrl.equals(baseUrl)) {
            throw new IllegalArgumentException("O endereço do Asaas precisa ser " + expectedUrl);
        }
        apiKey = requireSecret(apiKey, "Asaas API key");
        if (!apiKey.startsWith(prefix) || apiKey.length() == prefix.length()) {
            throw new IllegalArgumentException("Chave do Asaas incompatível com o ambiente.");
        }
        webhookToken = requireSecret(webhookToken, "Asaas webhook token");
        if (webhookToken.startsWith("$aact_")) {
            throw new IllegalArgumentException("Use um token próprio para o webhook do Asaas.");
        }
        if (userAgent == null || userAgent.isBlank()) {
            throw new IllegalArgumentException("Configure o User-Agent do Asaas.");
        }
        userAgent = userAgent.trim();
        if (webhookZone == null) {
            throw new IllegalArgumentException("Configure o fuso horário do webhook do Asaas.");
        }
    }

    private static String requireSecret(String value, String name) {
        if (value == null || value.isBlank() || value.chars().anyMatch(c -> c <= 32 || c >= 127)) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    @Override
    public String toString() {
        return "AsaasProperties[environment=" + environment + "]";
    }
}
