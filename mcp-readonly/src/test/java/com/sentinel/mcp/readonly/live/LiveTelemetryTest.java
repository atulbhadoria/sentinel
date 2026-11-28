package com.sentinel.mcp.readonly.live;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.sentinel.mcp.readonly.deployments.Deployment;
import com.sentinel.mcp.readonly.telemetry.LogLevel;
import com.sentinel.mcp.readonly.telemetry.LogLine;
import com.sentinel.mcp.readonly.telemetry.MetricSample;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** The live telemetry sources against WireMock stand-ins for Prometheus and a service's /ops endpoints. */
class LiveTelemetryTest {

    private WireMockServer server;
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    @Test
    void translatesDerivedMetricsToPromQlAndParsesTheRange() {
        server.stubFor(get(urlPathEqualTo("/api/v1/query_range")).willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBody("{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{},"
                        + "\"values\":[[1764330000,\"0.25\"],[1764330060,\"NaN\"],[1764330120,\"3.14159\"]]}]}}")));
        var source = new PrometheusMetricsSource(RestClient.create(), URI.create(server.baseUrl()), clock);

        List<MetricSample> samples = source.query("checkout", "http_request_duration_p99_seconds", Duration.ofMinutes(30));

        assertThat(samples).extracting(MetricSample::value).containsExactly(0.25, 3.1416);
        server.verify(getRequestedFor(urlPathEqualTo("/api/v1/query_range"))
                .withQueryParam("query", containing("histogram_quantile(0.99"))
                .withQueryParam("query", containing("service=\"checkout\""))
                .withQueryParam("step", com.github.tomakehurst.wiremock.client.WireMock.equalTo("30")));
    }

    @Test
    void rawMetricsAreFilteredByService() {
        assertThat(PromQl.query("checkout", "db_pool_active_connections"))
                .isEqualTo("max(db_pool_active_connections{service=\"checkout\"})");
    }

    @Test
    void emptyResultsAreEmptyAndErrorsAreReported() {
        server.stubFor(get(urlPathEqualTo("/api/v1/query_range")).inScenario("s").willReturn(aResponse()
                .withHeader("Content-Type", "application/json").withBody("{\"status\":\"success\",\"data\":{\"result\":[]}}")));
        var source = new PrometheusMetricsSource(RestClient.create(), URI.create(server.baseUrl()), clock);
        assertThat(source.query("checkout", "nope_total", Duration.ofMinutes(5))).isEmpty();

        server.stubFor(get(urlPathEqualTo("/api/v1/query_range")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("{\"status\":\"error\",\"error\":\"bad query\"}")));
        assertThatThrownBy(() -> source.query("checkout", "x", Duration.ofMinutes(5))).hasMessageContaining("bad query");
    }

    @Test
    void readsLogsAndDeploymentsFromOpsEndpoints() {
        server.stubFor(get(urlPathEqualTo("/ops/logs")).willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBody("[{\"at\":\"2026-11-28T11:59:00Z\",\"level\":\"WARN\",\"message\":\"Slow query (3100 ms)\"}]")));
        server.stubFor(get(urlPathEqualTo("/ops/deployments")).willReturn(aResponse().withHeader("Content-Type", "application/json")
                .withBody("[{\"version\":\"v2.14.0\",\"previousVersion\":\"v2.13.2\",\"deployedAt\":\"2026-11-28T11:40:00Z\",\"changeSummary\":\"email search\"}]")));
        var ops = new OpsEndpoints(RestClient.create(), new TelemetryProperties("live", null,
                Map.of("checkout", new TelemetryProperties.Service(URI.create(server.baseUrl())))));

        List<LogLine> logs = ops.fetch("checkout", LogLevel.WARN, Duration.ofMinutes(30), 50);
        List<Deployment> deployments = ops.recent("checkout", 10);

        assertThat(logs).singleElement().satisfies(l -> assertThat(l.message()).contains("Slow query"));
        assertThat(deployments).singleElement().satisfies(d -> assertThat(d.previousVersion()).isEqualTo("v2.13.2"));
        server.verify(getRequestedFor(urlPathEqualTo("/ops/logs")).withQueryParam("level", com.github.tomakehurst.wiremock.client.WireMock.equalTo("WARN"))
                .withQueryParam("sinceSeconds", com.github.tomakehurst.wiremock.client.WireMock.equalTo("1800")));
        assertThat(ops.recent("unknown-service", 10)).isEmpty();
    }
}
