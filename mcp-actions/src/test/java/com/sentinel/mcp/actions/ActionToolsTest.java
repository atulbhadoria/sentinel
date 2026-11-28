package com.sentinel.mcp.actions;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.sentinel.common.ApprovalTokens;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** Every way an action can be refused, and the one way it runs: with a matching human approval. */
class ActionToolsTest {

    static final String SECRET = "test-secret-test-secret-test-secret";
    static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");

    private WireMockServer target;
    private ActionTools tools;
    private final ApprovalTokens tokens = new ApprovalTokens(SECRET);

    @BeforeEach
    void start() {
        target = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        target.start();
        target.stubFor(post(urlEqualTo("/admin/restart")).willReturn(aResponse().withStatus(200).withBody("{\"restarted\":1}")));
        target.stubFor(post(urlEqualTo("/admin/rollback")).willReturn(aResponse().withStatus(500).withBody("boom")));
        target.stubFor(post(urlEqualTo("/admin/flags/new-search")).willReturn(aResponse().withStatus(200)));
        URI base = URI.create(target.baseUrl());
        ActionsProperties props = new ActionsProperties(SECRET,
                Map.of("checkout", new ActionsProperties.Target(base)),
                new ActionsProperties.Target(base),
                new ActionsProperties.Limits(2, 1, 10), "admin-secret");
        tools = new ActionTools(props, new ActionGate(tokens, Clock.fixed(NOW, ZoneOffset.UTC), new ObjectMapper()),
                new TargetClient(RestClient.builder(), "admin-secret"), new TicketLog());
    }

    @AfterEach
    void stop() {
        target.stop();
    }

    private String approve(String action, Map<String, ?> params, String key) {
        return tokens.sign(new ApprovalTokens.Claims("inc-1", "plan-1", 0, action,
                ApprovalTokens.paramsDigest(params), key, "alice", NOW.plusSeconds(600)));
    }

    @Test
    void approvedActionCallsTheTargetOnce() {
        String token = approve("restartService", Map.of("service", "checkout", "instanceLimit", 1), "k1");

        String result = tools.restartService("checkout", 1, token, false);

        assertThat(result).contains("\"status\":\"EXECUTED\"").contains("\"httpStatus\":200");
        target.verify(1, postRequestedFor(urlEqualTo("/admin/restart")).withRequestBody(equalToJson("{\"instanceLimit\":1}"))
                .withHeader("X-Admin-Token", com.github.tomakehurst.wiremock.client.WireMock.equalTo("admin-secret")));
    }

    @Test
    void retryingWithTheSameIdempotencyKeyDoesNotActTwice() {
        String token = approve("restartService", Map.of("service", "checkout", "instanceLimit", 1), "k1");

        String first = tools.restartService("checkout", 1, token, false);
        String second = tools.restartService("checkout", 1, token, false);

        assertThat(second).isEqualTo(first);
        target.verify(1, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void refusesWithoutApproval() {
        assertThatThrownBy(() -> tools.restartService("checkout", 1, null, false))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("missing approval token");
        assertThatThrownBy(() -> tools.restartService("checkout", 1, "v1.forged.token", false))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("not approved");
        target.verify(0, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void refusesWhenParametersDifferFromTheApprovedOnes() {
        String token = approve("restartService", Map.of("service", "checkout", "instanceLimit", 1), "k1");

        assertThatThrownBy(() -> tools.restartService("checkout", 2, token, false))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("parameters differ");
        target.verify(0, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void refusesATokenApprovedForADifferentAction() {
        String token = approve("scaleService", Map.of("service", "checkout", "instanceLimit", 1), "k1");

        assertThatThrownBy(() -> tools.restartService("checkout", 1, token, false))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("token is for scaleService");
    }

    @Test
    void blastRadiusLimitsApplyEvenToApprovedActions() {
        String token = approve("restartService", Map.of("service", "checkout", "instanceLimit", 5), "k1");

        assertThatThrownBy(() -> tools.restartService("checkout", 5, token, false))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("blast-radius");
        assertThatThrownBy(() -> tools.scaleService("checkout", 50, null, true))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("blast-radius");
        target.verify(0, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void refusesUnregisteredServicesAndFullCacheClears() {
        assertThatThrownBy(() -> tools.restartService("payments", 1, null, true))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("not a registered target");
        assertThatThrownBy(() -> tools.clearCache("checkout", "*", null, true))
                .isInstanceOf(ActionRejectedException.class).hasMessageContaining("no full clears");
        assertThatThrownBy(() -> tools.rollbackDeployment("checkout", "latest; rm -rf /", null, true))
                .isInstanceOf(ActionRejectedException.class);
    }

    @Test
    void dryRunDescribesTheCallWithoutApprovalAndWithoutContactingTheTarget() {
        String result = tools.restartService("checkout", 1, null, true);

        assertThat(result).contains("\"status\":\"DRY_RUN\"").contains("/admin/restart").contains("\"instanceLimit\":1");
        target.verify(0, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void targetFailuresAreRecordedAndNotRetriedUnderTheSameKey() {
        String token = approve("rollbackDeployment", Map.of("service", "checkout", "version", "v2.13.2"), "k2");

        String first = tools.rollbackDeployment("checkout", "v2.13.2", token, false);
        String retry = tools.rollbackDeployment("checkout", "v2.13.2", token, false);

        assertThat(first).contains("\"status\":\"FAILED\"").contains("\"httpStatus\":500");
        assertThat(retry).isEqualTo(first);
        target.verify(1, postRequestedFor(urlEqualTo("/admin/rollback")));
    }

    @Test
    void featureFlagsAndTicketsGoThroughTheSameGate() {
        assertThatThrownBy(() -> tools.toggleFeatureFlag("new-search", false, null, false))
                .isInstanceOf(ActionRejectedException.class);
        String flagToken = approve("toggleFeatureFlag", Map.of("flag", "new-search", "state", false), "k3");
        assertThat(tools.toggleFeatureFlag("new-search", false, flagToken, false)).contains("EXECUTED");

        String ticketToken = approve("openTicket", Map.of("summary", "Add index", "details", "orders.customer_email"), "k4");
        assertThat(tools.openTicket("Add index", "orders.customer_email", ticketToken, false)).contains("TICKET-");
    }
}
