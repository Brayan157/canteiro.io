package com.renovar.canteiro.io.platform.subscription.infrastructure.asaas;

import com.renovar.canteiro.io.platform.subscription.application.PaymentGateway;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayBillingMethod;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeRequest;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeResult;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeStatus;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayCustomerRequest;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayCustomerResult;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayEventIgnoredException;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayException;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhook;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookAuthenticationException;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookEventType;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookRequest;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public final class AsaasPaymentGateway implements PaymentGateway {

    private static final DateTimeFormatter ASAAS_DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final PaymentGatewayProviderCode PROVIDER_CODE = new PaymentGatewayProviderCode("ASAAS");

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final AsaasProperties properties;

    public AsaasPaymentGateway(
            RestClient restClient,
            ObjectMapper objectMapper,
            AsaasProperties properties
    ) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public PaymentGatewayProviderCode providerCode() {
        return PROVIDER_CODE;
    }

    @Override
    public PaymentGatewayCustomerResult createCustomer(PaymentGatewayCustomerRequest request) {
        AsaasCustomerResponse response = execute(() -> restClient.post()
                .uri("/customers")
                .body(new AsaasCustomerRequest(
                        request.name(),
                        request.document(),
                        request.email(),
                        request.phone(),
                        request.companyId().toString(),
                        true
                ))
                .retrieve()
                .body(AsaasCustomerResponse.class));
        if (response == null || response.id() == null || response.id().isBlank()) {
            throw new PaymentGatewayException("O Asaas devolveu um cliente sem ID.");
        }
        return new PaymentGatewayCustomerResult(response.id());
    }

    @Override
    public PaymentGatewayChargeResult createCharge(PaymentGatewayChargeRequest request) {
        AsaasChargeResponse response = execute(() -> restClient.post()
                .uri("/payments")
                .body(new AsaasChargeRequest(
                        request.externalCustomerId(),
                        toAsaasBillingType(request.billingMethod()),
                        request.amount(),
                        request.dueDate(),
                        "Assinatura do Canteiro.io",
                        request.idempotencyKey()
                ))
                .retrieve()
                .body(AsaasChargeResponse.class));
        if (response == null || response.id() == null || response.id().isBlank()) {
            throw new PaymentGatewayException("O Asaas devolveu uma cobrança sem ID.");
        }
        return new PaymentGatewayChargeResult(response.id(), toGatewayChargeStatus(response.status()), response.invoiceUrl());
    }

    @Override
    public void confirmReceivedOutside(String externalChargeId, LocalDate paidOn, java.math.BigDecimal amount) {
        if (externalChargeId == null || externalChargeId.isBlank() || paidOn == null || amount == null) {
            throw new IllegalArgumentException("Informe a cobrança, a data e o valor recebido.");
        }
        AsaasChargeResponse response = execute(() -> restClient.post()
                .uri("/payments/{id}/receiveInCash", externalChargeId.trim())
                .body(new AsaasReceiveInCashRequest(paidOn, amount, false))
                .retrieve()
                .body(AsaasChargeResponse.class));
        if (response == null || toGatewayChargeStatus(response.status()) != PaymentGatewayChargeStatus.CONFIRMED) {
            throw new PaymentGatewayException("O Asaas não confirmou o recebimento manual.");
        }
    }

    @Override
    public boolean cancelPendingRenewal(String externalChargeId, String expectedReference) {
        if (externalChargeId == null || externalChargeId.isBlank() || expectedReference == null
                || !(expectedReference.startsWith("subscription-cycle-")
                    || expectedReference.startsWith("subscription-annual-"))) return false;
        return deletePayment(externalChargeId, expectedReference, Set.of("PENDING"));
    }

    @Override
    public boolean cancelUnpaidCharge(String externalChargeId, String expectedReference) {
        if (externalChargeId == null || externalChargeId.isBlank() || expectedReference == null || expectedReference.isBlank()) return false;
        return deletePayment(externalChargeId, expectedReference, Set.of("PENDING", "OVERDUE"));
    }

    private boolean deletePayment(String externalChargeId, String expectedReference, Set<String> cancellable) {
        var payment = execute(() -> restClient.get().uri("/payments/{id}", externalChargeId)
                .retrieve().body(RenewalPayment.class));
        if (payment == null || !externalChargeId.equals(payment.id())
                || !expectedReference.equals(payment.externalReference())) return false;
        if (Boolean.TRUE.equals(payment.deleted())) return true;
        if (!Boolean.FALSE.equals(payment.deleted()) || payment.status() == null || !cancellable.contains(payment.status())) return false;
        var result = execute(() -> restClient.delete().uri("/payments/{id}", externalChargeId)
                .retrieve().body(RenewalPayment.class));
        return result != null && externalChargeId.equals(result.id()) && Boolean.TRUE.equals(result.deleted());
    }

    private record RenewalPayment(String id, String externalReference, String status, Boolean deleted) {}

    @Override
    public PaymentGatewayChargeStatus findChargeStatus(String externalChargeId) {
        if (externalChargeId == null || externalChargeId.isBlank()) {
            throw new IllegalArgumentException("Informe o ID externo da cobrança.");
        }
        AsaasChargeResponse response = execute(() -> restClient.get()
                .uri("/payments/{id}", externalChargeId.trim())
                .retrieve()
                .body(AsaasChargeResponse.class));
        if (response == null || response.id() == null || response.id().isBlank()) {
            throw new PaymentGatewayException("O Asaas devolveu uma cobrança sem ID.");
        }
        return toGatewayChargeStatus(response.status());
    }

    @Override
    public PaymentGatewayWebhook verifyAndParseWebhook(PaymentGatewayWebhookRequest request) {
        authenticateWebhook(request.headers().get("asaas-access-token"));
        try {
            AsaasWebhookPayload payload = objectMapper.readValue(request.rawPayload(), AsaasWebhookPayload.class);
            var eventType = toGatewayWebhookEventType(payload.event());
            if (payload.payment() == null || payload.payment().id() == null) {
                throw new PaymentGatewayException("O webhook do Asaas não identifica o pagamento.");
            }
            Map<String, String> attributes = new LinkedHashMap<>();
            putIfPresent(attributes, "status", payload.payment().status());
            putIfPresent(attributes, "billingType", payload.payment().billingType());
            putIfPresent(attributes, "externalReference", payload.payment().externalReference());
            return new PaymentGatewayWebhook(
                    payload.id(),
                    payload.payment().id(),
                    eventType,
                    LocalDateTime.parse(payload.dateCreated(), ASAAS_DATE_TIME)
                            .atZone(properties.webhookZone())
                            .toInstant(),
                    attributes
            );
        } catch (PaymentGatewayException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new PaymentGatewayException("O conteúdo do webhook do Asaas é inválido.", exception);
        }
    }

    private void authenticateWebhook(String receivedToken) {
        if (receivedToken == null || !MessageDigest.isEqual(
                properties.webhookToken().getBytes(StandardCharsets.UTF_8),
                receivedToken.getBytes(StandardCharsets.UTF_8)
        )) {
            throw new PaymentGatewayWebhookAuthenticationException("Asaas webhook authentication failed");
        }
    }

    private PaymentGatewayWebhookEventType toGatewayWebhookEventType(String event) {
        if (event == null) {
            throw new PaymentGatewayException("O webhook do Asaas veio sem tipo de evento.");
        }
        return switch (event) {
            case "PAYMENT_CREATED" -> PaymentGatewayWebhookEventType.CHARGE_CREATED;
            case "PAYMENT_CONFIRMED", "PAYMENT_RECEIVED" -> PaymentGatewayWebhookEventType.CHARGE_CONFIRMED;
            case "PAYMENT_OVERDUE" -> PaymentGatewayWebhookEventType.CHARGE_OVERDUE;
            case "PAYMENT_DELETED", "PAYMENT_REFUNDED" -> PaymentGatewayWebhookEventType.CHARGE_CANCELLED;
            default -> throw new PaymentGatewayEventIgnoredException(
                    event.matches("[A-Z_]{1,80}") ? event : "tipo não reconhecido");
        };
    }

    private PaymentGatewayChargeStatus toGatewayChargeStatus(String status) {
        if (status == null) {
            throw new PaymentGatewayException("A situação da cobrança no Asaas veio vazia.");
        }
        return switch (status) {
            case "CONFIRMED", "RECEIVED", "RECEIVED_IN_CASH" -> PaymentGatewayChargeStatus.CONFIRMED;
            case "OVERDUE" -> PaymentGatewayChargeStatus.OVERDUE;
            case "REFUNDED", "REFUND_REQUESTED", "DELETED" -> PaymentGatewayChargeStatus.CANCELLED;
            default -> PaymentGatewayChargeStatus.PENDING;
        };
    }

    private String toAsaasBillingType(PaymentGatewayBillingMethod billingMethod) {
        return switch (billingMethod) {
            case CREDIT_CARD -> "CREDIT_CARD";
            case PIX -> "PIX";
            case BANK_SLIP -> "BOLETO";
            case CUSTOMER_CHOICE -> "UNDEFINED";
        };
    }

    private <T> T execute(GatewayCall<T> call) {
        try {
            return call.execute();
        } catch (RestClientResponseException exception) {
            throw new PaymentGatewayException(
                    "A requisição ao Asaas falhou com HTTP " + exception.getStatusCode().value(), exception
            );
        } catch (RestClientException exception) {
            throw new PaymentGatewayException("Asaas request failed", exception);
        }
    }

    private void putIfPresent(Map<String, String> attributes, String name, String value) {
        if (value != null) {
            attributes.put(name, value);
        }
    }

    @FunctionalInterface
    private interface GatewayCall<T> {
        T execute();
    }

    private record AsaasCustomerRequest(
            String name,
            String cpfCnpj,
            String email,
            String mobilePhone,
            String externalReference,
            boolean notificationDisabled
    ) {
    }

    private record AsaasCustomerResponse(String id) {
    }

    private record AsaasChargeRequest(
            String customer,
            String billingType,
            java.math.BigDecimal value,
            LocalDate dueDate,
            String description,
            String externalReference
    ) {
    }

    private record AsaasChargeResponse(String id, String status, String invoiceUrl) {
    }

    private record AsaasReceiveInCashRequest(LocalDate paymentDate, java.math.BigDecimal value, boolean notifyCustomer) {
    }

    private record AsaasWebhookPayload(
            String id,
            String event,
            String dateCreated,
            AsaasWebhookPayment payment
    ) {
    }

    private record AsaasWebhookPayment(
            String id,
            String status,
            String billingType,
            String externalReference
    ) {
    }
}
