package com.sentinel.agents;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.sentinel.domain.PlannedAction;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** The JSON shape the planner's model returns. Plan id and revision are assigned by Sentinel. */
record PlanOutput(
        @NotBlank @JsonPropertyDescription("One sentence: what the plan does and why") String summary,
        @NotNull @JsonPropertyDescription("Ordered steps; empty when escalating") List<@Valid PlannedAction> steps,
        @JsonPropertyDescription("true if no allowlisted action is safe or would help") boolean escalate,
        @JsonPropertyDescription("Why escalating, when escalate is true") String escalationReason) {
}
