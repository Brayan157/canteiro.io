package com.renovar.canteiro.io.platform.subscription.application;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PaymentWebhookApplicationServiceTest {

    private final PaymentGateway gateway = mock(PaymentGateway.class);
    private final PaymentGatewayEventService events = mock(PaymentGatewayEventService.class);
    private final PaymentWebhookApplicationService service = new PaymentWebhookApplicationService(gateway, events);
    private final PaymentGatewayWebhookRequest request = new PaymentGatewayWebhookRequest(
            "{}".getBytes(StandardCharsets.UTF_8), Map.of("asaas-access-token", "token"), Instant.parse("2026-12-21T12:00:00Z"));

    @Test
    void acceptsAndDiscardsAuthenticEventsWithoutEffect() {
        when(gateway.verifyAndParseWebhook(any())).thenThrow(new PaymentGatewayEventIgnoredException("PAYMENT_UPDATED"));
        assertTrue(service.receive(request).isEmpty());
        verifyNoInteractions(events);
    }

    @Test
    void keepsRejectingUnauthenticatedAndMalformedWebhooks() {
        when(gateway.verifyAndParseWebhook(any())).thenThrow(new PaymentGatewayWebhookAuthenticationException("denied"))
                .thenThrow(new PaymentGatewayException("invalid"));
        assertThrows(PaymentGatewayWebhookAuthenticationException.class, () -> service.receive(request));
        assertThrows(PaymentGatewayException.class, () -> service.receive(request));
        verifyNoInteractions(events);
    }
}
