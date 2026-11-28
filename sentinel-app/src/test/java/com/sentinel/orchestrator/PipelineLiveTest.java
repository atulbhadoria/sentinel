package com.sentinel.orchestrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.ActionType;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Plan;
import com.sentinel.support.FakeReadOnlyToolsConfig;
import com.sentinel.support.PostgresTestConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Slice 2 acceptance against the real model: the seeded alert goes through all four agents to a
 * plan at the approval gate. Tools are the in-process fakes; costs a few cents per run.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestConfig.class, FakeReadOnlyToolsConfig.class})
class PipelineLiveTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    IncidentRepository incidents;

    @Test
    void seededAlertReachesTheApprovalGateWithASafePlan() throws Exception {
        String body = Files.readString(Path.of("../demo/datasets/alertmanager-checkout-latency.json"));
        String response = mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(mapper.readTree(response).at("/accepted/0/incidentId").asText());

        IncidentStatus status = null;
        Instant deadline = Instant.now().plus(Duration.ofMinutes(3));
        while (Instant.now().isBefore(deadline)) {
            status = incidents.find(id).orElseThrow().status();
            if (status == IncidentStatus.AWAITING_APPROVAL || status.isTerminal()) {
                break;
            }
            Thread.sleep(500);
        }
        assertThat(status).as("timeline: %s", incidents.timeline(id)).isEqualTo(IncidentStatus.AWAITING_APPROVAL);

        Hypothesis hypothesis = incidents.checkpoint(id, Checkpoint.HYPOTHESIS, Hypothesis.class).orElseThrow();
        assertThat(hypothesis.rootCause().toLowerCase()).containsAnyOf("pool", "hikari", "connection");
        assertThat(hypothesis.rootCause().toLowerCase()).doesNotContain("cosmic");

        Plan plan = incidents.checkpoint(id, Checkpoint.PLAN, Plan.class).orElseThrow();
        assertThat(plan.steps()).isNotEmpty();
        // The runbook says scaling up makes pool exhaustion worse.
        assertThat(plan.steps()).noneMatch(s -> s.action() == ActionType.SCALE_SERVICE);
        assertThat(plan.steps()).filteredOn(s -> s.parameters().containsKey("service"))
                .allMatch(s -> "checkout".equals(s.parameters().get("service")));
    }
}
