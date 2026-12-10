package com.renovar.canteiro.io.platform.subscription.application;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public record PaymentGatewayWebhookRequest(
        byte[] rawPayload,
        Map<String, String> headers,
        Instant receivedAt
) {

    public PaymentGatewayWebhookRequest {
        if (rawPayload == null || rawPayload.length == 0) {
            throw new IllegalArgumentException("O webhook do gateway veio sem conteúdo.");
        }
        if (headers == null || receivedAt == null) {
            throw new IllegalArgumentException("O webhook do gateway precisa ter cabeçalhos e horário de recebimento.");
        }
        rawPayload = rawPayload.clone();
        headers = normalizeHeaders(headers);
    }

    @Override
    public byte[] rawPayload() {
        return rawPayload.clone();
    }

    private static Map<String, String> normalizeHeaders(Map<String, String> headers) {
        Map<String, String> normalizedHeaders = new LinkedHashMap<>();
        headers.forEach((name, value) -> {
            if (name == null || name.isBlank() || value == null) {
                throw new IllegalArgumentException("Os cabeçalhos do webhook precisam ter nome e valor.");
            }
            String normalizedName = name.trim().toLowerCase(Locale.ROOT);
            if (normalizedHeaders.put(normalizedName, value) != null) {
                throw new IllegalArgumentException("O webhook do gateway tem cabeçalhos repetidos.");
            }
        });
        return Map.copyOf(normalizedHeaders);
    }
}
