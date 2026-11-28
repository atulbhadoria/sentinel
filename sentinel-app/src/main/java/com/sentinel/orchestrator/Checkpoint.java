package com.sentinel.orchestrator;

/** Agent outputs saved on the incident row as each step completes. */
public enum Checkpoint {
    TRIAGE("triage"),
    HYPOTHESIS("hypothesis"),
    PLAN("plan"),
    CRITIQUE("critique");

    final String column;

    Checkpoint(String column) {
        this.column = column;
    }
}
