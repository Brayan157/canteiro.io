package com.renovar.canteiro.io.platform.subscription.infrastructure.asaas;

import com.renovar.canteiro.io.platform.subscription.application.PaymentGateway;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "integrations.asaas", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(AsaasProperties.class)
public class AsaasConfiguration {

    @Bean
    PaymentGateway asaasPaymentGateway(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            AsaasProperties properties
    ) {
        RestClient restClient = restClientBuilder
                .baseUrl(properties.baseUrl())
                .defaultHeader("access_token", properties.apiKey())
                .defaultHeader("User-Agent", properties.userAgent())
                .build();
        return new AsaasPaymentGateway(restClient, objectMapper, properties);
    }
}
