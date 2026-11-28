package com.sentinel.mcp.readonly.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.sentinel.mcp.readonly.deployments.Deployment;
import com.sentinel.mcp.readonly.deployments.DeploymentHistory;
import com.sentinel.mcp.readonly.telemetry.LogLevel;
import com.sentinel.mcp.readonly.telemetry.LogLine;
import com.sentinel.mcp.readonly.telemetry.LogSource;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/** Logs and deployment history from each service's read-only {@code /ops} endpoints. GET only. */
public class OpsEndpoints implements LogSource, DeploymentHistory {

    private final RestClient http;
    private final TelemetryProperties properties;

    public OpsEndpoints(RestClient http, TelemetryProperties properties) {
        this.http = http;
        this.properties = properties;
    }

    @Override
    public List<LogLine> fetch(String service, LogLevel minLevel, Duration window, int limit) {
        URI base = base(service);
        if (base == null) {
            return List.of();
        }
        URI uri = UriComponentsBuilder.fromUri(base).path("/ops/logs").queryParam("level", minLevel.name())
                .queryParam("sinceSeconds", window.toSeconds()).queryParam("limit", limit).build().toUri();
        JsonNode body = http.get().uri(uri).retrieve().body(JsonNode.class);
        List<LogLine> lines = new ArrayList<>();
        if (body != null) {
            body.forEach(l -> lines.add(new LogLine(Instant.parse(l.get("at").asText()),
                    LogLevel.parse(l.get("level").asText()), l.path("message").asText())));
        }
        return lines;
    }

    @Override
    public List<Deployment> recent(String service, int limit) {
        URI base = base(service);
        if (base == null) {
            return List.of();
        }
        JsonNode body = http.get().uri(UriComponentsBuilder.fromUri(base).path("/ops/deployments").build().toUri())
                .retrieve().body(JsonNode.class);
        List<Deployment> out = new ArrayList<>();
        if (body != null) {
            for (JsonNode d : body) {
                if (out.size() >= limit) {
                    break;
                }
                out.add(new Deployment(service, d.path("version").asText(), d.path("previousVersion").asText(),
                        Instant.parse(d.get("deployedAt").asText()), "ci-bot", d.path("changeSummary").asText()));
            }
        }
        return out;
    }

    private URI base(String service) {
        TelemetryProperties.Service s = properties.services().get(service);
        return s == null ? null : s.baseUrl();
    }
}
