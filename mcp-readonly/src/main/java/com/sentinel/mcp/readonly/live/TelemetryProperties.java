package com.sentinel.mcp.readonly.live;

import java.net.URI;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where live telemetry comes from.
 *
 * @param mode          {@code stub} (fixtures, the default) or {@code live}
 * @param prometheusUrl Prometheus HTTP API base, for metrics
 * @param services      per-service base URL of its read-only {@code /ops} endpoints (logs, deployments)
 */
@ConfigurationProperties("sentinel.telemetry")
public record TelemetryProperties(String mode, URI prometheusUrl, Map<String, Service> services) {

    public record Service(URI baseUrl) {
    }

    public TelemetryProperties {
        mode = mode == null ? "stub" : mode;
        services = services == null ? Map.of() : Map.copyOf(services);
    }

    public boolean live() {
        return "live".equalsIgnoreCase(mode);
    }
}
