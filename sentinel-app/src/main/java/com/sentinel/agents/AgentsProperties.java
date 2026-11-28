package com.sentinel.agents;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Per-agent settings, so triage can run on a cheap model and diagnosis on a strong one. */
@Validated
@ConfigurationProperties("sentinel.agents")
public record AgentsProperties(
        @NotNull @Valid AgentSettings triage,
        @NotNull @Valid AgentSettings diagnosis,
        @NotNull @Valid AgentSettings planner,
        @NotNull @Valid AgentSettings critic) {
}
