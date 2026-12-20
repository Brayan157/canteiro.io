package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.infrastructure.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

@Component
@RequiredArgsConstructor
class RateLimitResponder {
    private static final Logger LOGGER = LoggerFactory.getLogger(RateLimitResponder.class);

    private final ObjectMapper objectMapper;
    // No máximo um aviso por minuto para cada chave: o próprio log não pode virar o estrago.
    private final TokenBuckets warnings = new TokenBuckets(1, Duration.ofMinutes(1), System::nanoTime);

    void reject(HttpServletRequest request, HttpServletResponse response, String limit, String key, long retryAfterSeconds)
            throws IOException {
        if (warnings.tryConsume(limit + ":" + key) == 0) {
            LOGGER.warn("Limite de requisições atingido: limite={} chave={}", limit, key);
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                "Muitas ações em pouco tempo. Aguarde " + waitText(retryAfterSeconds) + " e tente de novo.");
        problem.setType(URI.create("urn:canteiro:problem:rate-limited"));
        problem.setTitle(ErrorCode.RATE_LIMITED.name());
        problem.setProperty("code", ErrorCode.RATE_LIMITED.name());
        problem.setProperty("correlationId", CorrelationIdFilter.getCorrelationId(request));
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }

    private static String waitText(long seconds) {
        return seconds == 1 ? "1 segundo" : seconds + " segundos";
    }
}
