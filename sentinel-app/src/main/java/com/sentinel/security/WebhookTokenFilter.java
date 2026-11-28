package com.sentinel.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates alert sources on {@code POST /webhooks/alert} by a shared bearer token
 * (Alertmanager sends it via {@code http_config.authorization}). Fails closed: with no token
 * configured, every webhook call is rejected.
 */
public class WebhookTokenFilter extends OncePerRequestFilter {

    public static final String ROLE = "ALERT_SOURCE";
    private static final String PATH = "/webhooks/alert";

    private final byte[] expected;

    public WebhookTokenFilter(String token) {
        this.expected = token == null || token.isBlank() ? null : token.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATH.equals(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (expected != null && header != null && header.startsWith("Bearer ")) {
            byte[] presented = header.substring("Bearer ".length()).strip().getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(presented, expected)) {
                SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        "alert-source", null, List.of(new SimpleGrantedAuthority("ROLE_" + ROLE))));
            }
        }
        chain.doFilter(request, response);
    }
}
