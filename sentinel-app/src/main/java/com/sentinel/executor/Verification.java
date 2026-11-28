package com.sentinel.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Incident;
import com.sentinel.tools.readonly.ReadOnlyToolSource;
import java.time.Instant;
import java.util.Optional;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * Decides whether an incident resolved after its plan ran: either the alert source reported it
 * resolved, or the alert's triggering metric is back under the threshold given in its
 * {@code threshold} label. Uses the read-only metrics tool, like an investigator would.
 */
@Component
public class Verification {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(Verification.class);

    /** Outcome of one check. {@code evidence} says why. */
    public record Check(boolean resolved, String evidence) {
    }

    private final ReadOnlyToolSource tools;
    private final ObjectMapper mapper;

    public Verification(ReadOnlyToolSource tools, ObjectMapper mapper) {
        this.tools = tools;
        this.mapper = mapper;
    }

    public Check check(Incident incident, Instant executedAt) {
        boolean resolvedNotice = incident.timeline().stream()
                .anyMatch(e -> "alert.resolved".equals(e.step()) && e.at().isAfter(executedAt));
        if (resolvedNotice) {
            return new Check(true, "the alert source reports the alert resolved");
        }
        String threshold = incident.canonical().labels().get("threshold");
        if (threshold == null) {
            return new Check(false, "no resolved notice yet, and the alert has no threshold label to check the metric against");
        }
        double limit;
        try {
            limit = Double.parseDouble(threshold);
        } catch (NumberFormatException e) {
            return new Check(false, "threshold label is not a number: " + threshold);
        }
        Optional<Double> latest;
        try {
            latest = latestValue(incident);
        } catch (RuntimeException e) {
            log.warn("metric check for incident {} failed", incident.id(), e);
            return new Check(false, "metric query failed: " + e.getMessage());
        }
        if (latest.isEmpty()) {
            return new Check(false, "no recent samples of " + incident.canonical().metric());
        }
        boolean below = latest.get() < limit;
        return new Check(below, incident.canonical().metric() + " = " + latest.get() + (below ? " < " : " >= ") + limit);
    }

    private Optional<Double> latestValue(Incident incident) {
        ToolCallback queryMetrics = tools.tools().stream()
                .filter(t -> "queryMetrics".equals(t.getToolDefinition().name())).findFirst()
                .orElseThrow(() -> new IllegalStateException("queryMetrics tool is not available"));
        String out;
        try {
            out = queryMetrics.call(mapper.writeValueAsString(java.util.Map.of("service", incident.canonical().service(),
                    "metric", incident.canonical().metric(), "window", "2m")));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        int start = out.indexOf('\n');
        int end = out.lastIndexOf('\n');
        if (start < 0 || end <= start) {
            throw new IllegalStateException("unexpected queryMetrics output: " + out.substring(0, Math.min(200, out.length())));
        }
        JsonNode samples;
        try {
            samples = mapper.readTree(out.substring(start + 1, end)).path("samples");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("queryMetrics output is not JSON: " + e.getOriginalMessage());
        }
        return samples.isEmpty() ? Optional.empty() : Optional.of(samples.get(samples.size() - 1).path("value").asDouble());
    }
}
