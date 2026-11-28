package com.sentinel.orchestrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Severity;
import com.sentinel.domain.TimelineEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Durable incident state. Status changes are compare-and-set on the current status, so two
 * workers (or a worker and a restart) can never both advance the same incident.
 */
@Repository
public class IncidentRepository {

    private static final String TERMINAL = Arrays.stream(IncidentStatus.values())
            .filter(IncidentStatus::isTerminal).map(s -> "'" + s.name() + "'").collect(Collectors.joining(", "));

    /** Result of {@link #openOrAttach}: the open incident for the fingerprint and whether it was just created. */
    public record OpenResult(Incident incident, boolean created) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final MeterRegistry meters;

    public IncidentRepository(JdbcClient jdbc, ObjectMapper mapper, Clock clock, MeterRegistry meters) {
        this.meters = meters;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** Creates the incident, or returns the open one with the same fingerprint (enforced by a unique partial index). */
    public OpenResult openOrAttach(Incident candidate) {
        Timestamp now = Timestamp.from(clock.instant());
        int inserted = jdbc.sql("""
                        insert into incidents (id, fingerprint, source, severity, status, raw_payload, canonical, created_at, updated_at)
                        values (:id, :fingerprint, :source, :severity, :status, :raw, :canonical::jsonb, :now, :now)
                        on conflict (fingerprint) where status not in (%s) do nothing""".formatted(TERMINAL))
                .param("id", candidate.id())
                .param("fingerprint", candidate.fingerprint())
                .param("source", candidate.source().name())
                .param("severity", candidate.severity() == null ? null : candidate.severity().name())
                .param("status", candidate.status().name())
                .param("raw", candidate.rawPayload())
                .param("canonical", json(candidate.canonical()))
                .param("now", now)
                .update();
        if (inserted == 1) {
            candidate.timeline().forEach(e -> appendTimeline(candidate.id(), e));
            return new OpenResult(find(candidate.id()).orElseThrow(), true);
        }
        UUID existing = jdbc.sql("select id from incidents where fingerprint = :fp and status not in (%s)".formatted(TERMINAL))
                .param("fp", candidate.fingerprint()).query(UUID.class).single();
        return new OpenResult(find(existing).orElseThrow(), false);
    }

    public Optional<UUID> findOpenByFingerprint(String fingerprint) {
        return jdbc.sql("select id from incidents where fingerprint = :fp and status not in (%s)".formatted(TERMINAL))
                .param("fp", fingerprint).query(UUID.class).optional();
    }

    public Optional<Incident> find(UUID id) {
        Optional<Incident> incident = jdbc.sql("select * from incidents where id = :id").param("id", id)
                .query(this::mapRow).optional();
        return incident.map(i -> new Incident(i.id(), i.fingerprint(), i.source(), i.severity(), i.rawPayload(),
                i.canonical(), i.status(), timeline(i.id())));
    }

    public List<TimelineEvent> timeline(UUID id) {
        return jdbc.sql("select at, step, detail from incident_timeline where incident_id = :id order by id")
                .param("id", id)
                .query((rs, n) -> new TimelineEvent(rs.getTimestamp("at").toInstant(), rs.getString("step"), rs.getString("detail")))
                .list();
    }

    public void appendTimeline(UUID id, TimelineEvent event) {
        jdbc.sql("insert into incident_timeline (incident_id, at, step, detail) values (:id, :at, :step, :detail)")
                .param("id", id).param("at", Timestamp.from(event.at())).param("step", event.step())
                .param("detail", event.detail() == null ? "" : event.detail())
                .update();
    }

    /**
     * Moves the incident from {@code from} to {@code to}, saving an optional checkpoint in the same
     * statement. Returns false (and changes nothing) if the incident is no longer in {@code from}.
     */
    public boolean advance(UUID id, IncidentStatus from, IncidentStatus to, Checkpoint checkpoint, Object value) {
        String set = checkpoint == null ? "" : ", " + checkpoint.column + " = :value::jsonb";
        var spec = jdbc.sql("update incidents set status = :to, updated_at = :now, last_error = null, attempts = 0" + set
                        + " where id = :id and status = :from")
                .param("to", to.name()).param("from", from.name()).param("id", id)
                .param("now", Timestamp.from(clock.instant()));
        if (checkpoint != null) {
            spec = spec.param("value", json(value));
        }
        boolean advanced = spec.update() == 1;
        if (advanced && to.isTerminal()) {
            meters.counter("sentinel_incidents_closed", "status", to.name()).increment();
        }
        return advanced;
    }

    public void setSeverity(UUID id, Severity severity) {
        jdbc.sql("update incidents set severity = :s, updated_at = :now where id = :id")
                .param("s", severity.name()).param("now", Timestamp.from(clock.instant())).param("id", id).update();
    }

    /** Counts a failed attempt at the current step; returns the new attempt count. */
    public int recordFailure(UUID id, String error) {
        return jdbc.sql("update incidents set attempts = attempts + 1, last_error = :e, updated_at = :now where id = :id returning attempts")
                .param("e", error).param("now", Timestamp.from(clock.instant())).param("id", id)
                .query(Integer.class).single();
    }

    public <T> Optional<T> checkpoint(UUID id, Checkpoint checkpoint, Class<T> type) {
        return jdbc.sql("select " + checkpoint.column + "::text from incidents where id = :id").param("id", id)
                .query(String.class).optional()
                .map(text -> {
                    try {
                        return mapper.readValue(text, type);
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException("corrupt " + checkpoint.column + " checkpoint on " + id, e);
                    }
                });
    }

    /** Open incidents a worker should pick up: not terminal and not waiting for a human. */
    public List<UUID> findResumable() {
        return jdbc.sql("select id from incidents where status not in (%s) and status <> 'AWAITING_APPROVAL' order by created_at"
                        .formatted(TERMINAL))
                .query(UUID.class).list();
    }

    private Incident mapRow(ResultSet rs, int n) throws SQLException {
        try {
            String severity = rs.getString("severity");
            return new Incident(rs.getObject("id", UUID.class), rs.getString("fingerprint"),
                    AlertSource.valueOf(rs.getString("source")), severity == null ? null : Severity.valueOf(severity),
                    rs.getString("raw_payload"), mapper.readValue(rs.getString("canonical"), CanonicalAlert.class),
                    IncidentStatus.valueOf(rs.getString("status")), List.of());
        } catch (JsonProcessingException e) {
            throw new SQLException("corrupt canonical alert", e);
        }
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
