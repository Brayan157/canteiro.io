package com.renovar.canteiro.io.platform.subscription.infrastructure.asaas;

import com.renovar.canteiro.io.platform.subscription.application.PaymentGateway;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeStatus;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookEventType;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AsaasPropertiesTest {

    private static final String PROD = "https://api.asaas.com/v3";
    private static final String SANDBOX = "https://api-sandbox.asaas.com/v3";
    private static final String KEY = "$aact_prod_synthetic";
    private static final String TOKEN = "synthetic-webhook-token";

    @Test
    void requiresExplicitEnvironmentOnlyWhenEnabled() {
        var runner = new ApplicationContextRunner().withUserConfiguration(AsaasConfiguration.class)
                .withBean(RestClient.Builder.class, () -> RestClient.builder())
                .withBean(ObjectMapper.class, () -> JsonMapper.builder().build());
        runner.run(context -> assertThat(context).doesNotHaveBean(PaymentGateway.class));
        var enabled = runner.withPropertyValues("integrations.asaas.enabled=true",
                "integrations.asaas.base-url=" + PROD, "integrations.asaas.api-key=" + KEY,
                "integrations.asaas.webhook-token=" + TOKEN, "integrations.asaas.user-agent=test",
                "integrations.asaas.webhook-zone=UTC");
        enabled.run(context -> assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .rootCause().hasMessageContaining("ASAAS_ENVIRONMENT"));
        enabled.withPropertyValues("integrations.asaas.environment=PRODUCTION")
                .run(context -> assertThat(context).hasSingleBean(PaymentGateway.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "prod", "SANDBOX", "production", "PRODUCTION "})
    void rejectsImplicitOrMismatchedProduction(String environment) {
        assertThrows(IllegalArgumentException.class, () -> properties(environment, PROD, KEY, TOKEN));
    }

    @ParameterizedTest
    @ValueSource(strings = {SANDBOX, "http://api.asaas.com/v3", "https://api.asaas.com.invalid/v3",
            "https://user@api.asaas.com/v3", "https://api.asaas.com:443/v3", "https://api.asaas.com",
            PROD + "/", PROD + "?query", PROD + "#fragment", PROD + "/../v3"})
    void rejectsAnyOtherEndpoint(String url) {
        assertThrows(IllegalArgumentException.class, () -> properties("PRODUCTION", url, KEY, TOKEN));
    }

    @Test
    void rejectsMixedOrMissingSecretsAndRedactsDiagnostics() {
        assertThrows(IllegalArgumentException.class, () -> properties("SANDBOX", SANDBOX, KEY, TOKEN));
        for (String key : new String[]{"", "$aact_hmlg_test", "$aact_prod_", KEY + " "}) {
            assertThrows(IllegalArgumentException.class, () -> properties("PRODUCTION", PROD, key, TOKEN));
        }
        assertThrows(IllegalArgumentException.class, () -> properties("PRODUCTION", PROD, KEY, ""));
        assertThrows(IllegalArgumentException.class, () -> properties("PRODUCTION", PROD, KEY, KEY));
        assertThat(properties("PRODUCTION", PROD, KEY, TOKEN).toString()).doesNotContain(KEY, TOKEN);
    }

    @Test
    void routesProductionToMockAndMapsRefundByQueryAndAuthenticatedWebhook() {
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var gateway = new AsaasConfiguration().asaasPaymentGateway(builder, JsonMapper.builder().build(),
                properties("PRODUCTION", PROD, KEY, TOKEN));
        server.expect(requestTo(PROD + "/payments/pay_test"))
                .andExpect(header("access_token", KEY))
                .andExpect(header("User-Agent", "test"))
                .andRespond(withSuccess("""
                        {"id":"pay_test","status":"REFUNDED"}
                        """, MediaType.APPLICATION_JSON));
        assertThat(gateway.findChargeStatus("pay_test")).isEqualTo(PaymentGatewayChargeStatus.CANCELLED);
        server.verify();
        String payload = """
                {"id":"evt_test","event":"PAYMENT_REFUNDED","dateCreated":"2026-08-12 16:45:03",
                 "payment":{"id":"pay_test","status":"REFUNDED"}}
                """;
        var webhook = gateway.verifyAndParseWebhook(new PaymentGatewayWebhookRequest(
                payload.getBytes(StandardCharsets.UTF_8), Map.of("asaas-access-token", TOKEN), Instant.now()));
        assertThat(webhook.eventType()).isEqualTo(PaymentGatewayWebhookEventType.CHARGE_CANCELLED);
    }

    private AsaasProperties properties(String environment, String url, String key, String token) {
        return new AsaasProperties(environment, url, key, token, "test", ZoneId.of("UTC"));
    }
}
