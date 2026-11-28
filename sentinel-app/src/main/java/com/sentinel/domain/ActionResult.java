package com.sentinel.domain;

import java.time.Instant;

/** What happened when an action was sent to the action server. {@code output} is the server's (untrusted) answer. */
public record ActionResult(Status status, String output, Instant at) {

    public enum Status {
        /** The target performed the action. */
        EXECUTED,
        /** Described only; nothing changed. */
        DRY_RUN,
        /** The target or the action server reported a failure. */
        FAILED,
        /** The action server refused it (not approved, outside limits). Nothing changed. */
        REFUSED
    }

    public boolean ok() {
        return status == Status.EXECUTED || status == Status.DRY_RUN;
    }
}
