package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.regex.Pattern;

/** Teto por usuário logado, em todas as sessões dele. Roda logo depois de o token ser aceito. */
final class UserRateLimitFilter extends OncePerRequestFilter {
    private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");
    private static final Pattern HEAVY = Pattern.compile("/(pdf|spreadsheet|import|xml)(/|$)");

    private final RateLimitResponder responder;
    private final TokenBuckets requests;
    private final TokenBuckets writes;
    private final TokenBuckets heavy;

    UserRateLimitFilter(RequestRateLimitProperties properties, RateLimitResponder responder) {
        this.responder = responder;
        this.requests = new TokenBuckets(properties.userPerMinute(), Duration.ofMinutes(1), System::nanoTime);
        this.writes = new TokenBuckets(properties.userWritesPerMinute(), Duration.ofMinutes(1), System::nanoTime);
        this.heavy = new TokenBuckets(properties.userHeavyPerMinute(), Duration.ofMinutes(1), System::nanoTime);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken token) {
            String user = token.getName();
            if (rejected(requests, "usuario", user, request, response)) return;
            if (!READS.contains(request.getMethod())
                    && rejected(writes, "usuario-gravacao", user, request, response)) return;
            if (HEAVY.matcher(request.getRequestURI()).find()
                    && rejected(heavy, "usuario-arquivo", user, request, response)) return;
        }
        chain.doFilter(request, response);
    }

    private boolean rejected(TokenBuckets buckets, String limit, String user,
                             HttpServletRequest request, HttpServletResponse response) throws IOException {
        long wait = buckets.tryConsume(user);
        if (wait == 0) return false;
        responder.reject(request, response, limit, user, wait);
        return true;
    }
}
