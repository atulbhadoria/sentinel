package com.sentinel.domain;

/** What triage decided to do with an incident. */
public enum Routing {
    /** Run the full pipeline. */
    INVESTIGATE,
    /** Noise or already handled: close without investigating. */
    IGNORE,
    /** Too risky or unclear for automation: hand to a human now. */
    ESCALATE
}
