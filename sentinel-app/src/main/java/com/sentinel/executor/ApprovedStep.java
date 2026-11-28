package com.sentinel.executor;

import com.sentinel.domain.ActionType;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One step of an approved plan, as stored by the approval gate, with its execution state. */
public record ApprovedStep(UUID incidentId, UUID planId, int step, ActionType action, Map<String, Object> parameters,
                           String idempotencyKey, int blastRadius, String approvalToken, Instant expiresAt,
                           String status, String result, Instant executedAt) {

    public boolean pending() {
        return "PENDING".equals(status);
    }
}
