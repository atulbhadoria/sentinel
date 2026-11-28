package com.sentinel.security;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param users        users of the incident API; passwords are bcrypt ({@code {bcrypt}...}) or plain text, hashed at startup
 * @param webhookToken shared bearer token alert sources must send; blank rejects every alert
 */
@ConfigurationProperties("sentinel.security")
public record SecurityProperties(List<User> users, String webhookToken) {

    public record User(String username, String password, List<String> roles) {
    }

    public SecurityProperties {
        users = users == null ? List.of() : List.copyOf(users);
    }
}
