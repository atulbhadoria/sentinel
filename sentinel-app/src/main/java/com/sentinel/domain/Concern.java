package com.sentinel.domain;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** One problem the critic found. {@code step} is the 0-based plan step, or null for the plan as a whole. */
public record Concern(Integer step, @NotBlank String concern, @NotNull RiskLevel severity) {
}
