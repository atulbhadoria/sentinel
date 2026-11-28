package com.sentinel.tools.readonly;

import java.time.Instant;

/** One point of a metric time series. */
public record MetricSample(Instant at, double value) {
}
