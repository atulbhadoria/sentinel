package com.sentinel.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * An investigation of one alert (or one group of alerts sharing a fingerprint).
 *
 * <p>Immutable: state changes return a new instance, which keeps checkpointing (Slice 2) simple.
 */
public record Incident(
        UUID id,
        String fingerprint,
        AlertSource source,
        Severity severity,
        String rawPayload,
        CanonicalAlert canonical,
        IncidentStatus status,
        List<TimelineEvent> timeline) {

    public Incident {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(fingerprint, "fingerprint");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(canonical, "canonical");
        Objects.requireNonNull(status, "status");
        timeline = timeline == null ? List.of() : List.copyOf(timeline);
    }

    public Incident withStatus(IncidentStatus newStatus, TimelineEvent event) {
        List<TimelineEvent> next = new ArrayList<>(timeline);
        next.add(event);
        return new Incident(id, fingerprint, source, severity, rawPayload, canonical, newStatus, next);
    }
}
