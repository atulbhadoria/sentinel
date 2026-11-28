package com.sentinel.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** The TriageAgent's classification of an incident. */
public record Triage(@NotNull Severity severity, @NotNull Routing routing, @NotBlank String rationale) {
}
