package com.sentinel.mcp.readonly.telemetry;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** Serves metrics from {@link StubTelemetry}. Used until the Prometheus source lands in Slice 3. */
public class StubMetricsSource implements MetricsSource {

    private final StubTelemetry telemetry;
    private final Clock clock;

    public StubMetricsSource(StubTelemetry telemetry, Clock clock) {
        this.telemetry = telemetry;
        this.clock = clock;
    }

    @Override
    public List<MetricSample> query(String service, String metric, Duration window) {
        Instant now = clock.instant();
        return telemetry.service(service).metrics().getOrDefault(metric, List.of()).stream()
                .filter(p -> p.secondsAgo() >= 0 && p.secondsAgo() <= window.toSeconds())
                .sorted(Comparator.comparingLong(StubTelemetry.Point::secondsAgo).reversed())
                .map(p -> new MetricSample(now.minusSeconds(p.secondsAgo()), p.value()))
                .toList();
    }
}
