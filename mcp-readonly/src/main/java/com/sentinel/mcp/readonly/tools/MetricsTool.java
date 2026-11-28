package com.sentinel.mcp.readonly.tools;

import com.sentinel.mcp.readonly.telemetry.MetricSample;
import com.sentinel.mcp.readonly.telemetry.MetricsSource;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.TimeWindow;
import com.sentinel.common.UntrustedContent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** Read-only investigation tool: metric time series for one service. */
public class MetricsTool {

    /** Keeps tool output small enough for the model's context; series are evenly downsampled. */
    static final int MAX_SAMPLES = 60;

    private final MetricsSource source;
    private final ObjectMapper mapper;

    public MetricsTool(MetricsSource source, ObjectMapper mapper) {
        this.source = source;
        this.mapper = mapper;
    }

    @Tool(name = "queryMetrics", resultConverter = PlainTextResultConverter.class, description = """
            Read-only. Returns time-series samples (oldest first) of one metric for one service \
            over a recent window. Returns an empty list if the metric is unknown.""")
    public String queryMetrics(
            @ToolParam(description = "Service name, lowercase, e.g. checkout") String service,
            @ToolParam(description = "Prometheus-style metric name, e.g. http_request_duration_p99_seconds") String metric,
            @ToolParam(description = "Look-back window: a number plus s, m, h or d, e.g. 30m. Max 24h.") String window) {
        String svc = ToolArguments.service(service);
        String name = ToolArguments.metric(metric);
        Duration span = TimeWindow.parse(window);
        List<MetricSample> samples = downsample(source.query(svc, name, span));
        return UntrustedContent.wrap("metrics", json(Map.of(
                "service", svc, "metric", name, "window", window.trim(), "samples", samples)));
    }

    static List<MetricSample> downsample(List<MetricSample> samples) {
        if (samples.size() <= MAX_SAMPLES) {
            return samples;
        }
        double step = (double) samples.size() / MAX_SAMPLES;
        return java.util.stream.IntStream.range(0, MAX_SAMPLES)
                .mapToObj(i -> samples.get((int) Math.floor(i * step)))
                .toList();
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize metrics", e);
        }
    }
}
