package com.sentinel.mcp.readonly.live;

import java.util.Map;

/**
 * Translates the metric names agents use into PromQL. Names and services have already been
 * validated against strict patterns, so they cannot inject query syntax; anything without a
 * derived definition is read as a raw series filtered by service.
 */
final class PromQl {

    private static final Map<String, String> DERIVED = Map.of(
            "http_request_duration_p99_seconds",
            "histogram_quantile(0.99, sum(rate(checkout_request_duration_seconds_bucket{service=\"%s\"}[1m])) by (le))",
            "http_request_duration_p50_seconds",
            "histogram_quantile(0.50, sum(rate(checkout_request_duration_seconds_bucket{service=\"%s\"}[1m])) by (le))",
            "http_requests_error_ratio",
            "sum(rate(checkout_errors_total{service=\"%1$s\"}[1m])) / clamp_min(sum(rate(checkout_requests_total{service=\"%1$s\"}[1m])), 1e-9)",
            "http_requests_per_second", "sum(rate(checkout_requests_total{service=\"%s\"}[1m]))",
            "cpu_usage_ratio", "max(process_cpu_usage{service=\"%s\"})",
            "memory_usage_ratio",
            "sum(jvm_memory_used_bytes{service=\"%1$s\",area=\"heap\"}) / sum(jvm_memory_max_bytes{service=\"%1$s\",area=\"heap\"})");

    private PromQl() {
    }

    static String query(String service, String metric) {
        String derived = DERIVED.get(metric);
        return derived != null ? derived.formatted(service) : "max(" + metric + "{service=\"" + service + "\"})";
    }
}
