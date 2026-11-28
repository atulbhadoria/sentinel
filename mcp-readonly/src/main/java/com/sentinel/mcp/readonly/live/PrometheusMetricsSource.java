package com.sentinel.mcp.readonly.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.sentinel.mcp.readonly.telemetry.MetricSample;
import com.sentinel.mcp.readonly.telemetry.MetricsSource;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/** Metrics from Prometheus' range-query API. */
public class PrometheusMetricsSource implements MetricsSource {

    static final int TARGET_POINTS = 60;

    private final RestClient http;
    private final URI base;
    private final Clock clock;

    public PrometheusMetricsSource(RestClient http, URI base, Clock clock) {
        this.http = http;
        this.base = base;
        this.clock = clock;
    }

    @Override
    public List<MetricSample> query(String service, String metric, Duration window) {
        Instant end = clock.instant();
        Instant start = end.minus(window);
        long step = Math.max(15, window.toSeconds() / TARGET_POINTS);
        URI uri = UriComponentsBuilder.fromUri(base).path("/api/v1/query_range")
                .queryParam("query", "{query}")
                .queryParam("start", start.getEpochSecond())
                .queryParam("end", end.getEpochSecond())
                .queryParam("step", step)
                // PromQL braces must be encoded as data, not read as URI template variables.
                .encode().buildAndExpand(java.util.Map.of("query", PromQl.query(service, metric))).toUri();
        JsonNode body = http.get().uri(uri).retrieve().body(JsonNode.class);
        List<MetricSample> samples = new ArrayList<>();
        if (body == null || !"success".equals(body.path("status").asText())) {
            throw new IllegalStateException("Prometheus query failed: " + (body == null ? "no body" : body.path("error").asText()));
        }
        JsonNode result = body.path("data").path("result");
        if (result.isEmpty()) {
            return samples;
        }
        for (JsonNode point : result.get(0).path("values")) {
            double value = parse(point.get(1).asText());
            if (!Double.isNaN(value)) {
                samples.add(new MetricSample(Instant.ofEpochSecond(point.get(0).asLong()), Math.round(value * 10000) / 10000.0));
            }
        }
        return samples;
    }

    private static double parse(String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }
}
