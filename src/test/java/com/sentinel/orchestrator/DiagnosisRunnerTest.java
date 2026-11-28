package com.sentinel.orchestrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sentinel.agents.DiagnosisAgent;
import com.sentinel.agents.DiagnosisException;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.AuditEntry;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Evidence;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.observability.AuditLog;
import com.sentinel.support.TestJson;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiagnosisRunnerTest {

    private final DiagnosisAgent agent = mock(DiagnosisAgent.class);
    private final List<AuditEntry> audit = new ArrayList<>();
    private final AuditLog auditLog = audit::add;
    private final DiagnosisRunner runner = new DiagnosisRunner(agent, auditLog, TestJson.mapper(),
            Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC));

    private final CanonicalAlert alert = new CanonicalAlert("CheckoutHighLatency", "checkout",
            "http_request_duration_p99_seconds", "p99 > 2s", Map.of(), null);

    @Test
    void successfulDiagnosisIsAuditedAndAdvancesTheIncident() {
        Hypothesis h = new Hypothesis("pool exhausted", 0.8, List.of(new Evidence("queryMetrics", "p99 up", "")), List.of());
        when(agent.diagnose(any())).thenReturn(h);

        DiagnosisRunner.Result result = runner.run(alert, AlertSource.SEED);

        assertThat(result.hypothesis()).isSameAs(h);
        assertThat(result.incident().status()).isEqualTo(IncidentStatus.DIAGNOSED);
        assertThat(result.incident().fingerprint()).hasSize(32);
        assertThat(result.incident().timeline()).extracting(TimelineEvent::step)
                .containsExactly("received", "diagnosis.started", "diagnosis.completed");
        assertThat(audit).extracting(AuditEntry::what).containsExactly("incident.received", "diagnosis.completed");
        assertThat(audit).allMatch(e -> e.incidentId().equals(result.incident().id()));
        assertThat(audit.get(1).actor()).isEqualTo("DiagnosisAgent");
        assertThat(audit.get(1).after()).contains("pool exhausted");
    }

    @Test
    void failedDiagnosisIsAuditedAndReportsTheFailedIncident() {
        when(agent.diagnose(any())).thenThrow(new DiagnosisException("budget exhausted"));

        assertThatThrownBy(() -> runner.run(alert, AlertSource.SEED))
                .isInstanceOfSatisfying(DiagnosisRunner.DiagnosisFailedException.class, e -> {
                    assertThat(e.incident().status()).isEqualTo(IncidentStatus.FAILED);
                    assertThat(e.getCause()).isInstanceOf(DiagnosisException.class);
                });
        assertThat(audit).extracting(AuditEntry::what).containsExactly("incident.received", "diagnosis.failed");
        assertThat(audit.get(1).why()).contains("budget exhausted");
    }
}
