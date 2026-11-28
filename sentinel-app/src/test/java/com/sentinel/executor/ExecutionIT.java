package com.sentinel.executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.ApprovalTokens;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.orchestrator.IncidentRepository;
import com.sentinel.orchestrator.IncidentWorkflow;
import com.sentinel.support.FakeActionClient;
import com.sentinel.support.FakeActionClientConfig;
import com.sentinel.support.FakeReadOnlyTools;
import com.sentinel.support.FakeReadOnlyToolsConfig;
import com.sentinel.support.PostgresTestConfig;
import com.sentinel.support.ScriptedChatModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * The executor end to end inside the app: approval, pre-flight dry-run, execution with single-use
 * tokens, verification, stop-at-first-failure, compensation through the approval gate, and the
 * guarantee that nothing executes without a human approval.
 */
// verify-timeout is wider than the default test value: tests act on VERIFYING incidents (post a resolved
// notice, rewind state) and must not race the timeout on a loaded machine.
@SpringBootTest(properties = {"sentinel.queue.workers=3", "sentinel.executor.verify-timeout=8s"})
@AutoConfigureMockMvc
@Import({PostgresTestConfig.class, FakeReadOnlyToolsConfig.class, FakeActionClientConfig.class, ExecutionIT.Model.class})
class ExecutionIT {

    @TestConfiguration(proxyBeanMethods = false)
    static class Model {
        @Bean
        @Primary
        ScriptedChatModel scriptedChatModel() {
            return new ScriptedChatModel();
        }
    }

    private static final ApprovalTokens TOKENS = new ApprovalTokens("test-approval-secret-test-approval-secret");

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    IncidentRepository incidents;

    @Autowired
    IncidentWorkflow workflow;

    @Autowired
    PlanExecutor executor;

    @Autowired
    FakeActionClient actions;

    @BeforeEach
    void reset() {
        actions.reset();
        FakeReadOnlyTools.RECOVERED.set(false);
    }

    @AfterEach
    void cleanUp() {
        FakeReadOnlyTools.RECOVERED.set(false);
    }

    @Test
    void approvedPlanIsDryRunThenExecutedInOrderThenVerified() throws Exception {
        String alert = "CheckoutHighLatency" + suffix();
        UUID id = awaitingApproval(alert);

        approve(id);
        await(id, IncidentStatus.VERIFYING);

        assertThat(executedTools(id)).containsExactly("rollbackDeployment", "openTicket");
        assertThat(actions.calls.indexOf(actions.calls.stream().filter(FakeActionClient.Call::dryRun).findFirst().orElseThrow()))
                .as("dry-runs happen before any execution")
                .isLessThan(actions.calls.indexOf(actions.executions().get(0)));
        assertThat(jdbc.sql("select count(*) from approved_actions where incident_id = :id and approval_token is not null")
                .param("id", id).query(Integer.class).single()).as("tokens are single-use").isZero();

        fireResolved(alert);
        await(id, IncidentStatus.RESOLVED);

        assertThat(steps(id)).containsSubsequence("plan.approved", "execution.started", "action.executed", "action.executed",
                "verification.started", "verification.passed");
        assertThat(jdbc.sql("select count(*) from audit_log where incident_id = :id and actor = 'executor'").param("id", id)
                .query(Integer.class).single()).isGreaterThanOrEqualTo(4);
    }

    @Test
    void metricBackUnderTheThresholdAlsoCountsAsResolved() throws Exception {
        UUID id = awaitingApproval("CheckoutHighLatency" + suffix());
        FakeReadOnlyTools.RECOVERED.set(true);

        approve(id);
        await(id, IncidentStatus.RESOLVED);

        assertThat(lastDetail(id)).contains("http_request_duration_p99_seconds = 0.26 < 2.0");
    }

    @Test
    void aFailedStepStopsThePlanAndCompensationGoesBackToAHuman() throws Exception {
        UUID id = awaitingApproval("CheckoutHighLatency" + suffix());
        actions.failTool = "openTicket";

        approve(id);
        await(id, IncidentStatus.AWAITING_APPROVAL);

        JsonNode plan = view(id).get("plan");
        assertThat(plan.get("compensationFor").asText()).isNotBlank();
        assertThat(plan.at("/steps/0/action").asText()).isEqualTo("ROLLBACK_DEPLOYMENT");
        assertThat(plan.at("/steps/0/parameters/version").asText()).as("undo the rollback").isEqualTo("v2.14.0");
        assertThat(steps(id)).containsSubsequence("action.executed", "action.failed", "compensation.proposed");

        // Compensation is approved like any plan, runs, and hands the incident to a human.
        actions.failTool = null;
        approve(id);
        await(id, IncidentStatus.ESCALATED);
        assertThat(lastDetail(id)).contains("compensating plan executed");
    }

    @Test
    void notResolvedInTimeProposesCompensation() throws Exception {
        UUID id = awaitingApproval("CheckoutHighLatency" + suffix());

        approve(id);
        await(id, IncidentStatus.AWAITING_APPROVAL);

        assertThat(steps(id)).contains("compensation.proposed");
        assertThat(view(id).at("/plan/compensationFor").asText()).isNotBlank();
    }

    @Test
    void aStepRefusedAtDryRunChangesNothing() throws Exception {
        UUID id = awaitingApproval("CheckoutHighLatency" + suffix());
        actions.refuseDryRunTool = "openTicket";

        approve(id);
        await(id, IncidentStatus.ESCALATED);

        assertThat(executedTools(id)).isEmpty();
        assertThat(lastDetail(id)).contains("dry-run refused step 1").contains("nothing was changed");
    }

    @Test
    void nothingExecutesWithoutAHumanApproval() throws Exception {
        UUID id = awaitingApproval("CheckoutHighLatency" + suffix());

        workflow.process(id);
        assertThat(incidents.find(id).orElseThrow().status()).isEqualTo(IncidentStatus.AWAITING_APPROVAL);
        assertThatThrownBy(() -> executor.execute(incidents.find(id).orElseThrow())).hasMessageContaining("refusing to execute");

        // Forging the status without an approval record gets the incident escalated, not executed.
        jdbc.sql("update incidents set status = 'APPROVED' where id = :id").param("id", id).update();
        workflow.process(id);

        assertThat(incidents.find(id).orElseThrow().status()).isEqualTo(IncidentStatus.ESCALATED);
        assertThat(lastDetail(id)).contains("approved steps do not match the plan");
        assertThat(actions.executions()).isEmpty();
    }

    @Test
    void anExpiredApprovalIsNeverUsed() throws Exception {
        UUID id = awaitingApproval("CheckoutHighLatency" + suffix());
        approve(id);
        await(id, IncidentStatus.VERIFYING);
        // Rewind to a just-approved state whose tokens have expired.
        jdbc.sql("""
                        update approved_actions set status = 'PENDING', executed_at = null, approval_token = 'v1.x.y',
                               expires_at = now() - interval '1 minute' where incident_id = :id""").param("id", id).update();
        jdbc.sql("update incidents set status = 'APPROVED' where id = :id").param("id", id).update();
        actions.reset();

        workflow.process(id);

        assertThat(incidents.find(id).orElseThrow().status()).isEqualTo(IncidentStatus.ESCALATED);
        assertThat(lastDetail(id)).contains("approval expired");
        assertThat(actions.calls).isEmpty();
    }

    private UUID awaitingApproval(String alertName) throws Exception {
        UUID id = UUID.fromString(mapper.readTree(fire(alertName, "firing")).at("/accepted/0/incidentId").asText());
        await(id, IncidentStatus.AWAITING_APPROVAL);
        return id;
    }

    private void approve(UUID id) throws Exception {
        String planId = view(id).at("/plan/id").asText();
        mvc.perform(post("/api/incidents/{id}/approval", id).with(httpBasic("alice", "alice-password"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"planId\":\"" + planId + "\",\"decision\":\"APPROVE\"}"))
                .andExpect(status().isOk());
    }

    private void fireResolved(String alertName) throws Exception {
        fire(alertName, "resolved");
    }

    private String fire(String alertName, String alertStatus) throws Exception {
        String body = Files.readString(Path.of("../demo/datasets/alertmanager-checkout-latency.json"))
                .replace("CheckoutHighLatency", alertName).replace("\"status\": \"firing\"", "\"status\": \"" + alertStatus + "\"");
        return mvc.perform(post("/webhooks/alert").header("Authorization", "Bearer test-webhook-token")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private List<String> executedTools(UUID id) {
        return actions.executions().stream()
                .filter(c -> TOKENS.verify(c.approvalToken(), Instant.now()).incidentId().equals(id.toString()))
                .map(FakeActionClient.Call::tool).toList();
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

    private JsonNode view(UUID id) throws Exception {
        return mapper.readTree(mvc.perform(get("/api/incidents/{id}", id).with(httpBasic("victor", "victor-password")))
                .andReturn().getResponse().getContentAsString());
    }

    private List<String> steps(UUID id) {
        return incidents.timeline(id).stream().map(e -> e.step()).toList();
    }

    private String lastDetail(UUID id) {
        var timeline = incidents.timeline(id);
        return timeline.get(timeline.size() - 1).detail();
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
