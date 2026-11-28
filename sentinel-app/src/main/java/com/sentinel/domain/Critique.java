package com.sentinel.domain;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** The CriticAgent's review of a plan: risk, scope and blast radius. Shown to the human approver. */
public record Critique(
        @NotNull Verdict verdict,
        @NotBlank String summary,
        @NotNull List<@Valid Concern> concerns,
        @NotNull List<String> requiredChanges) {

    public Critique {
        concerns = concerns == null ? null : List.copyOf(concerns);
        requiredChanges = requiredChanges == null ? null : List.copyOf(requiredChanges);
    }
}
