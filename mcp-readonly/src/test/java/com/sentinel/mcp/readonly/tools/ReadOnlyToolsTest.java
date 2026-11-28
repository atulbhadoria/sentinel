package com.sentinel.mcp.readonly.tools;

import com.sentinel.mcp.readonly.telemetry.LogLevel;
import com.sentinel.mcp.readonly.telemetry.LogLine;
import com.sentinel.mcp.readonly.telemetry.MetricSample;
import com.sentinel.mcp.readonly.telemetry.StubLogSource;
import com.sentinel.mcp.readonly.telemetry.StubMetricsSource;
import com.sentinel.mcp.readonly.telemetry.StubTelemetry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;

class ReadOnlyToolsTest {

    private static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");
    private final ObjectMapper mapper = JsonMapper.builder().findAndAddModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private final StubTelemetry telemetry = new StubTelemetry(Map.of("checkout", new StubTelemetry.ServiceTelemetry(
            Map.of("cpu_usage_ratio", List.of(
                    new StubTelemetry.Point(7200, 0.9),   // outside a 1h window
                    new StubTelemetry.Point(1800, 0.3),
                    new StubTelemetry.Point(60, 0.4))),
            List.of(
                    new StubTelemetry.Entry(600, LogLevel.INFO, "GET / 200"),
                    new StubTelemetry.Entry(300, LogLevel.WARN, "pool waiting=3"),
                    new StubTelemetry.Entry(120, LogLevel.ERROR, "timeout"),
                    new StubTelemetry.Entry(30, LogLevel.ERROR, "x".repeat(800))))));

    private final MetricsTool metrics = new MetricsTool(new StubMetricsSource(telemetry, clock), mapper);
    private final LogsTool logs = new LogsTool(new StubLogSource(telemetry, clock), mapper);

    @Test
    void queryMetricsReturnsSamplesInWindowOldestFirstAsUntrustedData() throws Exception {
        String out = metrics.queryMetrics("checkout", "cpu_usage_ratio", "1h");

        JsonNode json = unwrap(out, "metrics");
        assertThat(json.get("samples")).hasSize(2);
        assertThat(json.get("samples").get(0).get("at").asText()).isEqualTo("2026-11-28T11:30:00Z");
        assertThat(json.get("samples").get(1).get("value").asDouble()).isEqualTo(0.4);
    }

    @Test
    void queryMetricsReturnsEmptyForUnknownMetricOrService() throws Exception {
        assertThat(unwrap(metrics.queryMetrics("checkout", "nope_total", "1h"), "metrics").get("samples")).isEmpty();
        assertThat(unwrap(metrics.queryMetrics("unknown-svc", "cpu_usage_ratio", "1h"), "metrics").get("samples")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Checkout", "checkout; rm -rf /", "../etc/passwd", "", "-checkout", "a b"})
    void toolsRejectServiceNamesOutsideTheAllowedShape(String service) {
        assertThatThrownBy(() -> metrics.queryMetrics(service, "cpu_usage_ratio", "1h"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> logs.fetchLogs(service, "INFO", "1h"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void queryMetricsRejectsBadMetricNames() {
        assertThatThrownBy(() -> metrics.queryMetrics("checkout", "rate(x[5m])", "1h"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void downsamplesLongSeries() {
        List<MetricSample> many = java.util.stream.IntStream.range(0, 500)
                .mapToObj(i -> new MetricSample(NOW.plusSeconds(i), i)).toList();

        List<MetricSample> out = MetricsTool.downsample(many);

        assertThat(out).hasSize(MetricsTool.MAX_SAMPLES);
        assertThat(out.get(0).value()).isZero();
    }

    @Test
    void fetchLogsFiltersByLevelAndWindow() throws Exception {
        JsonNode lines = unwrap(logs.fetchLogs("checkout", "warn", "6m"), "logs").get("lines");

        assertThat(lines).hasSize(3);
        assertThat(lines.get(0).get("message").asText()).isEqualTo("pool waiting=3");
        assertThat(lines.get(1).get("level").asText()).isEqualTo("ERROR");
    }

    @Test
    void fetchLogsTruncatesLongLines() throws Exception {
        JsonNode lines = unwrap(logs.fetchLogs("checkout", "ERROR", "1m"), "logs").get("lines");

        assertThat(lines.get(0).get("message").asText())
                .hasSize(LogsTool.MAX_LINE_LENGTH + "...[truncated]".length())
                .endsWith("...[truncated]");
    }

    @Test
    void fetchLogsRejectsUnknownLevels() {
        assertThatThrownBy(() -> logs.fetchLogs("checkout", "TRACE", "1h")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void stubSourceCapsLinesKeepingTheMostRecent() {
        List<LogLine> lines = new StubLogSource(telemetry, clock).fetch("checkout", LogLevel.DEBUG, java.time.Duration.ofHours(1), 2);

        assertThat(lines).extracting(LogLine::message).first().isEqualTo("timeout");
    }

    @Test
    void bundledFixtureLoadsAndContainsTheSeededIncident() {
        StubTelemetry bundled = StubTelemetry.load(new ClassPathResource("stubs/telemetry.json"), mapper);

        StubTelemetry.ServiceTelemetry checkout = bundled.service("checkout");
        assertThat(checkout.metrics()).containsKeys("http_request_duration_p99_seconds", "db_pool_active_connections");
        assertThat(checkout.logs()).anyMatch(e -> e.message().contains("Connection is not available"));
    }

    private JsonNode unwrap(String out, String source) throws Exception {
        String open = "<untrusted_data source=\"" + source + "\">\n";
        assertThat(out).startsWith(open).endsWith("\n</untrusted_data>");
        return mapper.readTree(out.substring(open.length(), out.length() - "\n</untrusted_data>".length()));
    }
}
