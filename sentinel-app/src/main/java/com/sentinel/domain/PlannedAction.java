package com.sentinel.domain;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;

/** One step of a remediation plan. Parameters are checked against the action catalog before anyone sees the plan. */
public record PlannedAction(
        @NotNull @JsonPropertyDescription("One of the allowlisted actions") ActionType action,
        @NotNull @JsonPropertyDescription("Parameters for the action, exactly as listed for it") Map<String, Object> parameters,
        @NotBlank @JsonPropertyDescription("Why this step, tied to the root cause") String rationale,
        @NotNull @JsonPropertyDescription("Risk of performing this step") RiskLevel risk) {

    public PlannedAction {
        parameters = parameters == null ? null : Map.copyOf(parameters);
    }
}
