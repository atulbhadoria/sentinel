package com.sentinel.mcp.actions;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param approvalSecret shared HMAC secret for approval tokens; required, no default
 * @param targets        services this server may act on, by name; anything else is refused
 * @param featureFlags   the target that hosts feature flags
 * @param limits         blast-radius limits applied even to approved actions
 * @param targetAdminToken sent to targets' admin endpoints as X-Admin-Token; may be blank
 */
@Validated
@ConfigurationProperties("sentinel.actions")
public record ActionsProperties(
        @NotBlank String approvalSecret,
        @NotNull Map<String, @Valid Target> targets,
        @NotNull @Valid Target featureFlags,
        @NotNull @Valid Limits limits,
        String targetAdminToken) {

    public record Target(@NotNull URI baseUrl) {
    }

    public record Limits(
            @Min(1) @Max(10) int maxRestartInstances,
            @Min(1) int minReplicas,
            @Min(1) @Max(100) int maxReplicas) {
    }
}
