package com.sentinel.security;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Users of the incident API. Passwords are bcrypt ({@code {bcrypt}...}) or plain text, which is hashed at startup. */
@ConfigurationProperties("sentinel.security")
public record SecurityProperties(List<User> users) {

    public record User(String username, String password, List<String> roles) {
    }

    public SecurityProperties {
        users = users == null ? List.of() : List.copyOf(users);
    }
}
