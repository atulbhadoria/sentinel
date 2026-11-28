package com.sentinel.intake;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sentinel.agents.DiagnosisException;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Evidence;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.orchestrator.DiagnosisRunner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;

@WebMvcTest(DevDiagnosisController.class)
class DevDiagnosisControllerTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private DiagnosisRunner runner;

    private static String seedAlert() throws Exception {
        return Files.readString(Path.of("../demo/datasets/seed-alert-checkout-latency.json"));
    }

    @Test
    void returnsTheHypothesisForTheSeededAlert() throws Exception {
        Incident incident = incident(IncidentStatus.DIAGNOSED);
        Hypothesis h = new Hypothesis("pool exhausted", 0.8, List.of(new Evidence("queryMetrics", "p99 up", "")), List.of());
        when(runner.run(any(CanonicalAlert.class), any(AlertSource.class))).thenReturn(new DiagnosisRunner.Result(incident, h));

        mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON).content(seedAlert()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.incidentId").value(incident.id().toString()))
                .andExpect(jsonPath("$.status").value("DIAGNOSED"))
                .andExpect(jsonPath("$.hypothesis.rootCause").value("pool exhausted"))
                .andExpect(jsonPath("$.hypothesis.evidence[0].tool").value("queryMetrics"));
    }

    @Test
    void rejectsAlertsWithInvalidServiceNamesBeforeAnyAgentRuns() throws Exception {
        String bad = seedAlert().replace("\"service\": \"checkout\"", "\"service\": \"checkout; rm -rf /\"");

        mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest());
        verify(runner, never()).run(any(), any());
    }

    @Test
    void guardrailRejectionsAre502WithTheIncidentId() throws Exception {
        Incident failed = incident(IncidentStatus.FAILED);
        when(runner.run(any(), any())).thenThrow(new DiagnosisRunner.DiagnosisFailedException(failed,
                new InvalidAgentOutputException("evidence cites tools that were not successfully called")));

        mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON).content(seedAlert()))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.type").value("urn:sentinel:problem:agent-output-invalid"))
                .andExpect(jsonPath("$.incidentId").value(failed.id().toString()));
    }

    @Test
    void incompleteDiagnosesAre502() throws Exception {
        when(runner.run(any(), any())).thenThrow(new DiagnosisRunner.DiagnosisFailedException(
                incident(IncidentStatus.FAILED), new DiagnosisException("budget exhausted")));

        mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON).content(seedAlert()))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.type").value("urn:sentinel:problem:diagnosis-incomplete"));
    }

    @Test
    void providerFailuresAre503() throws Exception {
        when(runner.run(any(), any())).thenThrow(new DiagnosisRunner.DiagnosisFailedException(
                incident(IncidentStatus.FAILED), new NonTransientAiException("401 Unauthorized")));

        mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON).content(seedAlert()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("urn:sentinel:problem:llm-unavailable"));
    }

    @Test
    void providerUnreachableIs503() throws Exception {
        when(runner.run(any(), any())).thenThrow(new DiagnosisRunner.DiagnosisFailedException(
                incident(IncidentStatus.FAILED), new ResourceAccessException("I/O error on POST request")));

        mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON).content(seedAlert()))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.type").value("urn:sentinel:problem:llm-unavailable"));
    }

    private static Incident incident(IncidentStatus status) {
        CanonicalAlert alert = new CanonicalAlert("CheckoutHighLatency", "checkout", "http_request_duration_p99_seconds",
                "", null, null);
        return new Incident(UUID.randomUUID(), "fp", AlertSource.SEED, null, "{}", alert, status, List.of());
    }
}
