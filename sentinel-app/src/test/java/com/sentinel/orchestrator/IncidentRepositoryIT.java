package com.sentinel.orchestrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Severity;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.support.PostgresTestConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Durable incident state against real Postgres, including the race the partial unique index exists for. */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({PostgresTestConfig.class, IncidentRepository.class, com.sentinel.AppConfig.class,
        org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration.class,
        io.micrometer.core.instrument.simple.SimpleMeterRegistry.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class IncidentRepositoryIT {

    @Autowired
    IncidentRepository repo;

    @Autowired
    JdbcClient jdbc;

    private static Incident incident(String fingerprint) {
        CanonicalAlert alert = new CanonicalAlert("HighLatency", "checkout", "http_request_duration_p99_seconds",
                "p99 > 2s", Map.of("severity", "critical"), Instant.parse("2026-11-28T11:40:00Z"));
        return new Incident(UUID.randomUUID(), fingerprint, AlertSource.ALERTMANAGER, Severity.SEV1, "{}", alert,
                IncidentStatus.RECEIVED, List.of(new TimelineEvent(Instant.now(), "received", "HighLatency")));
    }

    @Test
    void createsThenAttachesRepeatedFiringsToTheOpenIncident() {
        String fp = "fp-" + UUID.randomUUID();
        IncidentRepository.OpenResult first = repo.openOrAttach(incident(fp));
        IncidentRepository.OpenResult second = repo.openOrAttach(incident(fp));

        assertThat(first.created()).isTrue();
        assertThat(second.created()).isFalse();
        assertThat(second.incident().id()).isEqualTo(first.incident().id());
        assertThat(first.incident().canonical().service()).isEqualTo("checkout");
        assertThat(first.incident().timeline()).extracting(TimelineEvent::step).containsExactly("received");
    }

    @Test
    void concurrentDuplicateAlertsCreateExactlyOneInvestigation() throws Exception {
        String fp = "fp-" + UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(8);
        List<Callable<IncidentRepository.OpenResult>> calls = java.util.stream.IntStream.range(0, 16)
                .<Callable<IncidentRepository.OpenResult>>mapToObj(i -> () -> repo.openOrAttach(incident(fp))).toList();
        List<IncidentRepository.OpenResult> results = pool.invokeAll(calls).stream().map(f -> {
            try {
                return f.get();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).toList();
        pool.shutdown();

        assertThat(results).filteredOn(IncidentRepository.OpenResult::created).hasSize(1);
        assertThat(results).extracting(r -> r.incident().id()).containsOnly(results.get(0).incident().id());
    }

    @Test
    void aClosedIncidentDoesNotAbsorbANewFiring() {
        String fp = "fp-" + UUID.randomUUID();
        UUID first = repo.openOrAttach(incident(fp)).incident().id();
        assertThat(repo.advance(first, IncidentStatus.RECEIVED, IncidentStatus.IGNORED, null, null)).isTrue();

        IncidentRepository.OpenResult next = repo.openOrAttach(incident(fp));

        assertThat(next.created()).isTrue();
        assertThat(next.incident().id()).isNotEqualTo(first);
    }

    @Test
    void advanceIsCompareAndSetAndSavesTheCheckpoint() {
        UUID id = repo.openOrAttach(incident("fp-" + UUID.randomUUID())).incident().id();

        assertThat(repo.advance(id, IncidentStatus.RECEIVED, IncidentStatus.DIAGNOSING, Checkpoint.TRIAGE, Map.of("severity", "SEV1"))).isTrue();
        assertThat(repo.advance(id, IncidentStatus.RECEIVED, IncidentStatus.PLANNING, null, null))
                .as("second advance from a stale status must fail").isFalse();

        assertThat(repo.find(id).orElseThrow().status()).isEqualTo(IncidentStatus.DIAGNOSING);
        assertThat(repo.checkpoint(id, Checkpoint.TRIAGE, Map.class)).contains(Map.of("severity", "SEV1"));
        assertThat(repo.checkpoint(id, Checkpoint.PLAN, Map.class)).isEmpty();
    }

    @Test
    void resumableExcludesTerminalAndAwaitingApproval() {
        UUID working = repo.openOrAttach(incident("fp-" + UUID.randomUUID())).incident().id();
        UUID waiting = repo.openOrAttach(incident("fp-" + UUID.randomUUID())).incident().id();
        UUID done = repo.openOrAttach(incident("fp-" + UUID.randomUUID())).incident().id();
        jdbc.sql("update incidents set status = 'AWAITING_APPROVAL' where id = :id").param("id", waiting).update();
        jdbc.sql("update incidents set status = 'FAILED' where id = :id").param("id", done).update();

        assertThat(repo.findResumable()).contains(working).doesNotContain(waiting, done);
    }

    @Test
    void recordFailureCountsAttempts() {
        UUID id = repo.openOrAttach(incident("fp-" + UUID.randomUUID())).incident().id();

        assertThat(repo.recordFailure(id, "boom")).isEqualTo(1);
        assertThat(repo.recordFailure(id, "boom again")).isEqualTo(2);
    }

    @Test
    void auditLogIsAppendOnly() {
        UUID entry = UUID.randomUUID();
        jdbc.sql("insert into audit_log (id, actor, what, at) values (:id, 'test', 'x', now())").param("id", entry).update();

        assertThatThrownBy(() -> jdbc.sql("update audit_log set what = 'tampered' where id = :id").param("id", entry).update())
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("delete from audit_log where id = :id").param("id", entry).update())
                .hasStackTraceContaining("append-only");
    }
}
