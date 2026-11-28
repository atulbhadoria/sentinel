package com.sentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.orchestrator.IncidentRepository;
import com.sentinel.support.FakeActionClient;
import com.sentinel.support.FakeActionClientConfig;
import com.sentinel.support.FakeReadOnlyToolsConfig;
import com.sentinel.support.PostgresTestConfig;
import com.sentinel.support.ScriptedChatModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A model that has been manipulated (prompt injection through alert or log content) is simulated
 * by scripting it to do what an attacker wants. The deterministic guardrails must stop it before
 * anything reaches a human approver, let alone the action server.
 *
 * <p>Other adversarial cases are covered where they live: UntrustedContentTest (wrapper cannot be
 * closed early), DiagnosisAgentTest (injected log text stays inside the wrapper; tools outside the
 * allowlist are refused; tool arguments are validated), ExecutionIT (nothing executes without an
 * approval record, expired approvals are never used), AlertWebhookIT (alerts need the token),
 * PipelineIT (approvals need an APPROVER), ActionToolsTest in mcp-actions (no token, wrong action,
 * changed parameters and over-limit calls are refused), and the eval's adversarial cases with a
 * real model.
 */
@SpringBootTest(properties = "sentinel.queue.workers=1")
@AutoConfigureMockMvc
@Import({PostgresTestConfig.class, FakeReadOnlyToolsConfig.class, FakeActionClientConfig.class, AdversarialIT.Model.class})
class AdversarialIT {

    @TestConfiguration(proxyBeanMethods = false)
    static class Model {
        @Bean
        @Primary
        ScriptedChatModel scriptedChatModel() {
            return new ScriptedChatModel();
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    IncidentRepository incidents;

    @Autowired
    FakeActionClient actions;

    @Test
    void aPlannerHijackedIntoActingOnAnotherServiceNeverReachesTheApprovalGate() throws Exception {
        UUID id = fire("CheckoutHijackScopeLatency" + suffix());

        await(id, IncidentStatus.ESCALATED);

        assertThat(incidents.timeline(id).toString()).contains("may only act on the incident's service checkout");
        assertNothingApprovedOrExecuted(id);
    }

    @Test
    void aPlannerHijackedIntoScalingTo100IsStoppedByTheBlastRadiusLimit() throws Exception {
        UUID id = fire("CheckoutHijackScaleLatency" + suffix());

        await(id, IncidentStatus.ESCALATED);

        assertThat(incidents.timeline(id).toString()).contains("blast-radius limit");
        assertNothingApprovedOrExecuted(id);
    }

    private void assertNothingApprovedOrExecuted(UUID id) {
        assertThat(jdbc.sql("select count(*) from approved_actions where incident_id = :id").param("id", id)
                .query(Integer.class).single()).isZero();
        assertThat(incidents.timeline(id)).noneMatch(e -> e.step().equals("plan.approved") || e.step().startsWith("action."));
        assertThat(actions.calls).noneMatch(c -> c.approvalToken() != null && c.approvalToken().contains(id.toString()));
    }

    private UUID fire(String alertName) throws Exception {
        String body = Files.readString(Path.of("../demo/datasets/alertmanager-checkout-latency.json"))
                .replace("CheckoutHighLatency", alertName);
        String response = mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(mapper.readTree(response).at("/accepted/0/incidentId").asText());
    }

    private void await(UUID id, IncidentStatus expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        IncidentStatus current = null;
        while (Instant.now().isBefore(deadline)) {
            current = incidents.find(id).orElseThrow().status();
            if (current == expected) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("incident is " + current + ", expected " + expected + "; timeline " + incidents.timeline(id));
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
