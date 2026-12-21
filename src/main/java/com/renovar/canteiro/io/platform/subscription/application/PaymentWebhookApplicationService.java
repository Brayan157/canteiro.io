package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "integrations.asaas", name = "enabled", havingValue = "true")
public class PaymentWebhookApplicationService {

    private final PaymentGateway paymentGateway;
    private final PaymentGatewayEventService eventService;

    /**
     * Um aviso autêntico sem efeito na cobrança é aceito e descartado. Responder com erro faria o gateway repetir a
     * entrega e, depois de várias falhas, interromper a fila com os avisos de pagamento.
     */
    public Optional<PaymentGatewayEvent> receive(PaymentGatewayWebhookRequest request) {
        PaymentGatewayWebhook webhook;
        try {
            webhook = paymentGateway.verifyAndParseWebhook(request);
        } catch (PaymentGatewayEventIgnoredException ignored) {
            log.info("{}", ignored.getMessage());
            return Optional.empty();
        }
        return Optional.of(eventService.receiveVerifiedWebhook(paymentGateway.providerCode(), webhook, request.receivedAt()));
    }
}
