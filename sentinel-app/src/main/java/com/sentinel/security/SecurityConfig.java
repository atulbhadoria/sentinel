package com.sentinel.security;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;

/**
 * Who may do what over HTTP. Deciding on a plan needs an authenticated APPROVER; the approver's
 * identity comes from authentication, never from the request body. Alert sources authenticate
 * with a shared bearer token.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    public static final String APPROVER = "APPROVER";
    public static final String VIEWER = "VIEWER";
    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    SecurityFilterChain api(HttpSecurity http, SecurityProperties properties) throws Exception {
        if (properties.webhookToken() == null || properties.webhookToken().isBlank()) {
            log.warn("no webhook token configured (set SENTINEL_WEBHOOK_TOKEN): every alert will be rejected");
        }
        return http
                .csrf(csrf -> csrf.disable()) // stateless API with HTTP Basic: no cookies, so no CSRF exposure
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers(HttpMethod.POST, "/webhooks/alert").hasRole(WebhookTokenFilter.ROLE)
                        .requestMatchers(HttpMethod.POST, "/api/incidents/*/approval").hasRole(APPROVER)
                        .requestMatchers(HttpMethod.GET, "/api/**").hasAnyRole(APPROVER, VIEWER)
                        .anyRequest().denyAll())
                .addFilterBefore(new WebhookTokenFilter(properties.webhookToken()), BasicAuthenticationFilter.class)
                .httpBasic(Customizer.withDefaults())
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService users(SecurityProperties properties, PasswordEncoder encoder) {
        List<UserDetails> users = new ArrayList<>();
        for (SecurityProperties.User u : properties.users()) {
            if (u.username() == null || u.username().isBlank() || u.password() == null || u.password().isBlank()) {
                continue;
            }
            String password = u.password().startsWith("{") ? u.password() : encoder.encode(u.password());
            users.add(User.withUsername(u.username()).password(password)
                    .roles(u.roles() == null ? new String[0] : u.roles().toArray(String[]::new)).build());
        }
        if (users.stream().noneMatch(u -> u.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_" + APPROVER)))) {
            log.warn("no approver configured (set SENTINEL_APPROVER_PASSWORD): plans can be produced but never approved");
        }
        return new InMemoryUserDetailsManager(users);
    }
}
