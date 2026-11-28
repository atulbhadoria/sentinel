package com.sentinel.mcp.readonly.telemetry;

import java.time.Instant;

/** One point of a metric time series. */
public record MetricSample(Instant at, double value) {
}
