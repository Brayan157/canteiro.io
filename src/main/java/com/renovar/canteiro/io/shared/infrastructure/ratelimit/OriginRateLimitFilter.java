package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.HexFormat;

/**
 * Teto por origem. Roda logo depois do CORS e antes da autenticação, que consulta o banco a cada requisição.
 * O IP vem do servidor; atrás do Caddy, é o X-Forwarded-For que ele mesmo escreve.
 */
final class OriginRateLimitFilter extends OncePerRequestFilter {
    private final RateLimitResponder responder;
    private final TokenBuckets requests;
    private final TokenBuckets publicWrites;

    OriginRateLimitFilter(RequestRateLimitProperties properties, RateLimitResponder responder) {
        this.responder = responder;
        this.requests = new TokenBuckets(properties.originPerMinute(), Duration.ofMinutes(1), System::nanoTime);
        this.publicWrites = new TokenBuckets(properties.publicWritesPer10Minutes(), Duration.ofMinutes(10), System::nanoTime);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = originKey(request.getRemoteAddr());
        long wait = requests.tryConsume(origin);
        if (wait > 0) {
            responder.reject(request, response, "origem", origin, wait);
            return;
        }
        if (isPublicWrite(request)) {
            wait = publicWrites.tryConsume(origin);
            if (wait > 0) {
                responder.reject(request, response, "cadastro-publico", origin, wait);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    // Login e MFA têm proteção própria; renovar a sessão e sair são rotina e ficam só no teto geral.
    private static boolean isPublicWrite(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) return false;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.startsWith("/api/v1/onboarding/")
                || path.startsWith("/api/v1/auth/activat")
                || path.startsWith("/api/v1/auth/password-reset/");
    }

    /** Em IPv6 um único cliente recebe um bloco /64 inteiro; contar por endereço deixaria o limite inútil. */
    static String originKey(String address) {
        if (address == null || address.indexOf(':') < 0) return String.valueOf(address);
        try {
            InetAddress parsed = InetAddress.getByName(address);
            return parsed instanceof Inet6Address
                    ? HexFormat.of().formatHex(parsed.getAddress(), 0, 8) + "/64"
                    : parsed.getHostAddress();
        } catch (UnknownHostException invalid) {
            return address;
        }
    }
}
