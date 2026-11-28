package com.sentinel.memory;

import java.time.Instant;
import java.util.UUID;

/** A summary of an earlier incident on the same service, offered to agents as context. */
public record PastIncident(UUID id, Instant at, String alertName, String status, String rootCause, String planSummary) {
}
