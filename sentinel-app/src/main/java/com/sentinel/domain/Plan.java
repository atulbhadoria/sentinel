package com.sentinel.domain;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

/**
 * A remediation plan. {@code id} and {@code revision} are assigned by Sentinel; a human approves a
 * specific plan id, so a revised plan always needs a fresh approval.
 *
 * @param escalate         true when the planner found no safe automated remediation
 * @param escalationReason why, when {@code escalate} is true
 * @param compensationFor  set when this plan undoes an earlier plan that failed or did not resolve
 *                         the incident; such a plan still needs its own human approval
 */
public record Plan(
        @NotNull UUID id,
        int revision,
        @NotBlank String summary,
        @NotNull List<@Valid PlannedAction> steps,
        boolean escalate,
        String escalationReason,
        UUID compensationFor) {

    public Plan {
        steps = steps == null ? null : List.copyOf(steps);
    }

    public Plan(UUID id, int revision, String summary, List<PlannedAction> steps, boolean escalate, String escalationReason) {
        this(id, revision, summary, steps, escalate, escalationReason, null);
    }

    public boolean isCompensation() {
        return compensationFor != null;
    }
}
