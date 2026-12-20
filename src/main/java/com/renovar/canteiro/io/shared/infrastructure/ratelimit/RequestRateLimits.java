package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import jakarta.servlet.Filter;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.CorsFilter;

/**
 * Coloca os limites na cadeia de segurança. Os filtros não são beans de propósito: o Spring Boot
 * registraria cada um também fora da cadeia, antes do CORS, e o navegador não leria o aviso.
 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(RequestRateLimitProperties.class)
public class RequestRateLimits {
    private final RequestRateLimitProperties properties;
    private final RateLimitResponder responder;

    public void addTo(HttpSecurity security, Class<? extends Filter> authenticationFilter) {
        if (!properties.enabled()) return;
        security.addFilterAfter(new OriginRateLimitFilter(properties, responder), CorsFilter.class)
                .addFilterAfter(new UserRateLimitFilter(properties, responder), authenticationFilter);
    }
}
