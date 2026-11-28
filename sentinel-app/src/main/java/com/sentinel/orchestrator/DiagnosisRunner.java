package com.sentinel.orchestrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.agents.DiagnosisAgent;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.AuditEntry;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.intake.Fingerprints;
import com.sentinel.observability.AuditLog;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Slice 1's one-step pipeline: alert to incident to hypothesis, audited at each step.
 * Grows into the durable four-agent state machine in Slice 2.
 */
@Service
public class DiagnosisRunner {

    private final DiagnosisAgent agent;
    private final AuditLog audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    public DiagnosisRunner(DiagnosisAgent agent, AuditLog audit, ObjectMapper mapper, Clock clock) {
        this.agent = agent;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    public Result run(CanonicalAlert alert, AlertSource source) {
        Incident incident = new Incident(UUID.randomUUID(), Fingerprints.of(alert), source, null,
                json(alert), alert, IncidentStatus.RECEIVED,
                List.of(new TimelineEvent(clock.instant(), "received", alert.alertName())));
        audit(incident, "system", "incident.received", "alert accepted for diagnosis", "", json(alert));

        incident = incident.withStatus(IncidentStatus.DIAGNOSING,
                new TimelineEvent(clock.instant(), "diagnosis.started", "DiagnosisAgent"));
        try {
            Hypothesis hypothesis = agent.diagnose(incident);
            incident = incident.withStatus(IncidentStatus.DIAGNOSED,
                    new TimelineEvent(clock.instant(), "diagnosis.completed", hypothesis.rootCause()));
            audit(incident, "DiagnosisAgent", "diagnosis.completed", hypothesis.rootCause(),
                    IncidentStatus.DIAGNOSING.name(), json(hypothesis));
            return new Result(incident, hypothesis);
        } catch (RuntimeException e) {
            Incident failed = incident.withStatus(IncidentStatus.FAILED,
                    new TimelineEvent(clock.instant(), "diagnosis.failed", e.getMessage()));
            audit(failed, "DiagnosisAgent", "diagnosis.failed", e.getClass().getSimpleName() + ": " + e.getMessage(),
                    IncidentStatus.DIAGNOSING.name(), IncidentStatus.FAILED.name());
            throw new DiagnosisFailedException(failed, e);
        }
    }

    private void audit(Incident incident, String actor, String what, String why, String before, String after) {
        audit.record(new AuditEntry(UUID.randomUUID(), incident.id(), actor, what, clock.instant(), why, before, after));
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize " + value.getClass().getSimpleName(), e);
        }
    }

    public record Result(Incident incident, Hypothesis hypothesis) {
    }

    /** Carries the failed incident so callers can report its id and timeline. */
    public static class DiagnosisFailedException extends RuntimeException {
        private final transient Incident incident;

        public DiagnosisFailedException(Incident incident, RuntimeException cause) {
            super(cause.getMessage(), cause);
            this.incident = incident;
        }

        public Incident incident() {
            return incident;
        }
    }
}
