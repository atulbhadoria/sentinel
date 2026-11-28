package com.sentinel.domain;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * The DiagnosisAgent's conclusion about an incident's root cause.
 *
 * <p>{@code rootCause}, {@code confidence} and {@code evidence} come from the model and are
 * schema-validated; {@code toolCalls} is Sentinel's own record of what the agent did.
 */
public record Hypothesis(
        @NotBlank String rootCause,
        @DecimalMin("0.0") @DecimalMax("1.0") double confidence,
        @NotEmpty List<@Valid Evidence> evidence,
        @NotNull List<ToolCallRecord> toolCalls) {

    public Hypothesis {
        evidence = evidence == null ? null : List.copyOf(evidence);
        toolCalls = toolCalls == null ? null : List.copyOf(toolCalls);
    }
}
