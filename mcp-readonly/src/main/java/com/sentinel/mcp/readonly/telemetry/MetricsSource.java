package com.sentinel.mcp.readonly.telemetry;

import java.time.Duration;
import java.util.List;

/** Read-only access to metrics. Slice 1 uses a stub; Slice 3 adds a Prometheus-backed source. */
public interface MetricsSource {

    /** Samples for the metric over the last {@code window}, oldest first. Empty if unknown. */
    List<MetricSample> query(String service, String metric, Duration window);
}
