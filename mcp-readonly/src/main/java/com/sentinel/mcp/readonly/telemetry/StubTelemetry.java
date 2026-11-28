package com.sentinel.mcp.readonly.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.Resource;

/**
 * Canned telemetry loaded from a JSON fixture, with timestamps relative to "now" so the data always
 * looks current. Shared by the stub metrics and log sources.
 */
public record StubTelemetry(Map<String, ServiceTelemetry> services) {

    public record ServiceTelemetry(Map<String, List<Point>> metrics, List<Entry> logs) {
        public ServiceTelemetry {
            metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
            logs = logs == null ? List.of() : List.copyOf(logs);
        }
    }

    /** A metric value observed {@code secondsAgo} seconds before now. */
    public record Point(long secondsAgo, double value) {
    }

    /** A log line written {@code secondsAgo} seconds before now. */
    public record Entry(long secondsAgo, LogLevel level, String message) {
    }

    public StubTelemetry {
        services = services == null ? Map.of() : Map.copyOf(services);
    }

    public static StubTelemetry load(Resource resource, ObjectMapper mapper) {
        try (InputStream in = resource.getInputStream()) {
            return mapper.readValue(in, StubTelemetry.class);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot load stub telemetry from " + resource, e);
        }
    }

    public ServiceTelemetry service(String name) {
        return services.getOrDefault(name, new ServiceTelemetry(Map.of(), List.of()));
    }
}
