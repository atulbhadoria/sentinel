package com.sentinel.orchestrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.ApprovalTokens;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.support.FakeActionClient;
import com.sentinel.support.FakeActionClientConfig;
import com.sentinel.support.FakeReadOnlyToolsConfig;
import com.sentinel.support.PostgresTestConfig;
import com.sentinel.support.ScriptedChatModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
 * Slice 2 acceptance: an alert hits the webhook and flows through triage, diagnosis, planning and
 * critique to a structured plan waiting at the approval gate. Everything is real (Postgres,
 * workers, orchestrator, guardrails, security) except the model, which is scripted.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresTestConfig.class, FakeReadOnlyToolsConfig.class, FakeActionClientConfig.class, PipelineIT.Model.class})
class PipelineIT {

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
    JdbcClient jdbc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    ScriptedChatModel model;

    @Autowired
    IncidentRepository incidents;

    @Autowired
    IncidentWorkflow workflow;

    @Autowired
    FakeActionClient actions;

    @Test
    void alertFlowsThroughAllFourAgentsToAPlanAtTheApprovalGate() throws Exception {
        UUID id = fire("CheckoutHighLatency" + suffix());

        awaitStatus(id, IncidentStatus.AWAITING_APPROVAL);

        JsonNode incident = view(id);
        assertThat(incident.at("/severity").asText()).isEqualTo("SEV1");
        assertThat(incident.at("/triage/routing").asText()).isEqualTo("INVESTIGATE");
        assertThat(incident.at("/hypothesis/rootCause").asText()).contains("connection pool");
        assertThat(incident.at("/hypothesis/toolCalls")).hasSize(3);
        assertThat(incident.at("/plan/steps/0/action").asText()).isEqualTo("ROLLBACK_DEPLOYMENT");
        assertThat(incident.at("/critique/verdict").asText()).isEqualTo("APPROVE");
        assertThat(steps(incident)).containsSubsequence("received", "triage.completed", "diagnosis.completed",
                "plan.proposed", "critique.approve");
        assertThat(jdbc.sql("select actor from audit_log where incident_id = :id order by at").param("id", id)
                .query(String.class).list())
                .containsSubsequence("intake", "TriageAgent", "DiagnosisAgent", "RemediationPlannerAgent", "CriticAgent");

        // Every model call is costed and attributed: triage 1, diagnosis 2, planner 2, critic 1.
        JsonNode cost = incident.get("cost");
        assertThat(cost.get("calls").asInt()).isEqualTo(6);
        assertThat(cost.get("promptTokens").asLong()).isEqualTo(6000);
        assertThat(cost.get("costUsd").asDouble()).isEqualTo(6 * (1000 * 0.40 + 200 * 1.60) / 1_000_000, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(cost.get("byAgent").findValuesAsText("agent"))
                .containsExactly("TriageAgent", "DiagnosisAgent", "RemediationPlannerAgent", "CriticAgent");
    }

    @Test
    void onlyAnAuthenticatedApproverCanApproveAndOnlyTheCurrentPlan() throws Exception {
        UUID id = fire("CheckoutHighLatency" + suffix());
        awaitStatus(id, IncidentStatus.AWAITING_APPROVAL);
        String planId = view(id).at("/plan/id").asText();
        String approve = "{\"planId\":\"" + planId + "\",\"decision\":\"APPROVE\",\"comment\":\"rollback is safe\"}";

        mvc.perform(post("/api/incidents/{id}/approval", id).contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/incidents/{id}/approval", id).with(httpBasic("victor", "victor-password"))
                        .contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/incidents/{id}/approval", id).with(httpBasic("alice", "alice-password"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approve.replace(planId, UUID.randomUUID().toString())))
                .andExpect(status().isConflict());
        assertThat(incidents.find(id).orElseThrow().status()).isEqualTo(IncidentStatus.AWAITING_APPROVAL);

        mvc.perform(post("/api/incidents/{id}/approval", id).with(httpBasic("alice", "alice-password"))
                        .contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));

        // Each step carries a token the action server will accept for exactly that action.
        ApprovalTokens tokens = new ApprovalTokens("test-approval-secret-test-approval-secret");
        List<Map<String, Object>> actions = jdbc.sql("select * from approved_actions where incident_id = :id order by step")
                .param("id", id).query().listOfRows();
        assertThat(actions).hasSize(2);
        FakeActionClient.Call rollback = awaitExecution(id, "rollbackDeployment");
        ApprovalTokens.Claims claims = tokens.verify(rollback.approvalToken(), Instant.now());
        assertThat(claims.action()).isEqualTo("rollbackDeployment");
        assertThat(claims.approver()).isEqualTo("alice");
        assertThat(claims.paramsDigest()).isEqualTo(ApprovalTokens.paramsDigest(Map.of("service", "checkout", "version", "v2.13.2")));
        assertThat(claims.idempotencyKey()).isEqualTo(id + ":" + planId + ":0");
        assertThat(jdbc.sql("select actor from audit_log where incident_id = :id and what = 'plan.approved'").param("id", id)
                .query(String.class).single()).isEqualTo("human:alice");

        // A decision is final.
        mvc.perform(post("/api/incidents/{id}/approval", id).with(httpBasic("alice", "alice-password"))
                        .contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isConflict());
    }

    @Test
    void rejectionClosesTheIncidentWithoutApprovedActions() throws Exception {
        UUID id = fire("CheckoutHighLatency" + suffix());
        awaitStatus(id, IncidentStatus.AWAITING_APPROVAL);
        String planId = view(id).at("/plan/id").asText();

        mvc.perform(post("/api/incidents/{id}/approval", id).with(httpBasic("alice", "alice-password"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":\"" + planId + "\",\"decision\":\"REJECT\",\"comment\":\"handling manually\"}"))
                .andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(jdbc.sql("select count(*) from approved_actions where incident_id = :id").param("id", id)
                .query(Integer.class).single()).isZero();
    }

    @Test
    void criticRevisionLoopsBackToThePlannerOnce() throws Exception {
        UUID id = fire("CheckoutReviseLatency" + suffix());

        awaitStatus(id, IncidentStatus.AWAITING_APPROVAL);

        JsonNode incident = view(id);
        assertThat(steps(incident)).containsSubsequence("plan.proposed", "critique.revise", "plan.revised", "critique.approve");
        assertThat(incident.at("/plan/revision").asInt()).isEqualTo(1);
    }

    @Test
    void triageCanCloseNoiseWithoutInvestigating() throws Exception {
        int diagnosesBefore = model.calls("diagnosis");
        UUID id = fire("NoiseTestAlert" + suffix());

        awaitStatus(id, IncidentStatus.IGNORED);

        assertThat(model.calls("diagnosis")).isEqualTo(diagnosesBefore);
    }

    @Test
    void repeatedFailuresEscalateToAHumanInsteadOfLooping() throws Exception {
        UUID id = fire("BrokenCheckoutLatency" + suffix());

        awaitStatus(id, IncidentStatus.ESCALATED);

        List<String> steps = steps(view(id));
        assertThat(steps.stream().filter("step.failed"::equals)).hasSize(3);
        assertThat(steps).last().isEqualTo("escalated");
    }

    @Test
    void permanentProviderErrorsEscalateWithoutRetrying() throws Exception {
        UUID id = fire("RetiredModelCheckoutLatency" + suffix());

        awaitStatus(id, IncidentStatus.ESCALATED);

        List<String> steps = steps(view(id));
        assertThat(steps.stream().filter("step.failed"::equals)).hasSize(1);
        assertThat(view(id).at("/timeline").toString()).contains("permanent provider error");
    }

    @Test
    void resumesFromTheLastCheckpointWithoutRepeatingCompletedSteps() throws Exception {
        // An incident whose triage and diagnosis were saved before a crash, as found on restart.
        UUID id = fire("CheckoutHighLatency" + suffix());
        awaitStatus(id, IncidentStatus.AWAITING_APPROVAL);
        UUID resumed = UUID.randomUUID();
        jdbc.sql("""
                        insert into incidents (id, fingerprint, source, severity, status, raw_payload, canonical, triage, hypothesis, created_at, updated_at)
                        select :new, :fp, source, severity, 'PLANNING', raw_payload, canonical, triage, hypothesis, now(), now()
                        from incidents where id = :id""")
                .param("new", resumed).param("fp", "resume-" + resumed).param("id", id).update();
        int triages = model.calls("triage");
        int diagnoses = model.calls("diagnosis");

        workflow.process(resumed);

        assertThat(incidents.find(resumed).orElseThrow().status()).isEqualTo(IncidentStatus.AWAITING_APPROVAL);
        assertThat(model.calls("triage")).isEqualTo(triages);
        assertThat(model.calls("diagnosis")).isEqualTo(diagnoses);
    }

    private FakeActionClient.Call awaitExecution(UUID incidentId, String tool) throws InterruptedException {
        ApprovalTokens tokens = new ApprovalTokens("test-approval-secret-test-approval-secret");
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (Instant.now().isBefore(deadline)) {
            for (FakeActionClient.Call c : actions.executions()) {
                if (c.tool().equals(tool) && tokens.verify(c.approvalToken(), Instant.now()).incidentId().equals(incidentId.toString())) {
                    return c;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError(tool + " was not executed for " + incidentId);
    }

    private UUID fire(String alertName) throws Exception {
        String body = Files.readString(Path.of("../demo/datasets/alertmanager-checkout-latency.json"))
                .replace("CheckoutHighLatency", alertName);
        String response = mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(mapper.readTree(response).at("/accepted/0/incidentId").asText());
    }

    private void awaitStatus(UUID id, IncidentStatus expected) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        IncidentStatus current = null;
        while (Instant.now().isBefore(deadline)) {
            current = incidents.find(id).orElseThrow().status();
            if (current == expected) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("incident " + id + " is " + current + ", expected " + expected
                + "; timeline: " + incidents.timeline(id));
    }

    private JsonNode view(UUID id) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/incidents/{id}", id).with(httpBasic("victor", "victor-password")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private static List<String> steps(JsonNode incident) {
        List<String> steps = new java.util.ArrayList<>();
        incident.get("timeline").forEach(e -> steps.add(e.get("step").asText()));
        return steps;
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
