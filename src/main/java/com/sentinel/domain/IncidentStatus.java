package com.sentinel.domain;

/** Lifecycle of an incident through the pipeline. Slice 1 uses RECEIVED, DIAGNOSING, DIAGNOSED and FAILED. */
public enum IncidentStatus {
    RECEIVED,
    TRIAGING,
    DIAGNOSING,
    DIAGNOSED,
    PLANNING,
    REVIEWING,
    AWAITING_APPROVAL,
    EXECUTING,
    VERIFYING,
    RESOLVED,
    ESCALATED,
    FAILED
}
