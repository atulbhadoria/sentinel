package com.sentinel.intake;

import com.sentinel.domain.AuditEntry;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.observability.AuditLog;
import com.sentinel.orchestrator.IncidentRepository;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Records an alert: a new incident for a new fingerprint, or a timeline entry on the open incident
 * that already has it. New incidents are enqueued only after the transaction commits, so a worker
 * never sees an incident that does not exist yet.
 */
@Service
public class IntakeService {

    /** What happened to one alert. */
    public record Outcome(UUID incidentId, String fingerprint, boolean created, boolean resolvedNotice) {
    }

    private final IncidentRepository incidents;
    private final AuditLog audit;
    private final IncidentQueue queue;
    private final Clock clock;

    public IntakeService(IncidentRepository incidents, AuditLog audit, IncidentQueue queue, Clock clock) {
        this.incidents = incidents;
        this.audit = audit;
        this.queue = queue;
        this.clock = clock;
    }

    @Transactional
    public Optional<Outcome> accept(NormalizedAlert normalized, com.sentinel.domain.AlertSource source) {
        String fingerprint = Fingerprints.of(normalized.alert());
        if (normalized.resolved()) {
            // The source says the alert stopped firing. Recorded for verification; it never starts work.
            return incidents.findOpenByFingerprint(fingerprint).map(id -> {
                incidents.appendTimeline(id, new TimelineEvent(clock.instant(), "alert.resolved",
                        "source reports the alert is no longer firing"));
                audit.record(new AuditEntry(UUID.randomUUID(), id, "intake", "alert.resolved", clock.instant(),
                        "resolved notice for fingerprint " + fingerprint, "", ""));
                return new Outcome(id, fingerprint, false, true);
            });
        }
        Incident candidate = new Incident(UUID.randomUUID(), fingerprint, source, normalized.reportedSeverity(),
                normalized.rawJson(), normalized.alert(), IncidentStatus.RECEIVED,
                List.of(new TimelineEvent(clock.instant(), "received", normalized.alert().alertName())));
        IncidentRepository.OpenResult result = incidents.openOrAttach(candidate);
        UUID id = result.incident().id();
        if (result.created()) {
            audit.record(new AuditEntry(UUID.randomUUID(), id, "intake", "incident.received",
                    clock.instant(), "new alert fingerprint " + fingerprint, "", normalized.rawJson()));
            afterCommit(() -> queue.enqueue(id));
        } else {
            incidents.appendTimeline(id, new TimelineEvent(clock.instant(), "alert.repeated",
                    "same alert fired again; attached to this investigation"));
            audit.record(new AuditEntry(UUID.randomUUID(), id, "intake", "incident.deduplicated",
                    clock.instant(), "open incident already has fingerprint " + fingerprint, "", ""));
        }
        return Optional.of(new Outcome(id, fingerprint, result.created(), false));
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
