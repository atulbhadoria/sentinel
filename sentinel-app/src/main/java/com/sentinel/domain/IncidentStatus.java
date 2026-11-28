package com.sentinel.domain;

import java.util.EnumSet;
import java.util.Set;

/** Lifecycle of an incident through the pipeline. */
public enum IncidentStatus {
    RECEIVED,
    TRIAGING,
    DIAGNOSING,
    DIAGNOSED,
    PLANNING,
    REVIEWING,
    AWAITING_APPROVAL,
    APPROVED,
    EXECUTING,
    VERIFYING,
    RESOLVED,
    /** Triage judged the alert not worth investigating. */
    IGNORED,
    /** A human rejected the plan. */
    REJECTED,
    /** Handed to a human: unsafe, unclear or failed to resolve. */
    ESCALATED,
    FAILED;

    /** Statuses after which an investigation is over. Must match the partial index in V1 migration. */
    public static final Set<IncidentStatus> TERMINAL = EnumSet.of(RESOLVED, IGNORED, REJECTED, ESCALATED, FAILED);

    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }
}
