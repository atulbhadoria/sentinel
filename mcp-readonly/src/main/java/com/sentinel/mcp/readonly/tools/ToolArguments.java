package com.sentinel.mcp.readonly.tools;

import com.sentinel.common.Identifiers;
import java.util.regex.Pattern;

/** Validates model-supplied tool arguments. Arguments are untrusted input, like any request body. */
final class ToolArguments {

    private static final Pattern SERVICE = Pattern.compile(Identifiers.SERVICE);
    private static final Pattern METRIC = Pattern.compile(Identifiers.METRIC);

    private ToolArguments() {
    }

    static String service(String service) {
        if (service == null || !SERVICE.matcher(service).matches()) {
            throw new IllegalArgumentException("invalid service name: " + service);
        }
        return service;
    }

    static String metric(String metric) {
        if (metric == null || !METRIC.matcher(metric).matches()) {
            throw new IllegalArgumentException("invalid metric name: " + metric);
        }
        return metric;
    }
}
