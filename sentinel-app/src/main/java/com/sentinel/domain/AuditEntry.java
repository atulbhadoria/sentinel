package com.sentinel.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One audited decision or action.
 *
 * @param actor  who decided: an agent name, "system" or a human identity
 * @param what   what was decided or done, e.g. "diagnosis.completed"
 * @param why    the reason or rationale, may be empty
 * @param before state before, may be empty
 * @param after  state after, may be empty
 */
public record AuditEntry(UUID id, UUID incidentId, String actor, String what, Instant when,
                         String why, String before, String after) {
}
