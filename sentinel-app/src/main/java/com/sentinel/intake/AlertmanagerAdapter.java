package com.sentinel.intake;

import com.fasterxml.jackson.databind.JsonNode;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Prometheus Alertmanager webhook (payload version 4). The service comes from the {@code service}
 * label (else {@code job}); the metric from a {@code metric} label or annotation, which Sentinel's
 * alert rules set.
 */
@Component
class AlertmanagerAdapter implements AlertAdapter {

    private final Validator validator;

    AlertmanagerAdapter(Validator validator) {
        this.validator = validator;
    }

    @Override
    public AlertSource source() {
        return AlertSource.ALERTMANAGER;
    }

    @Override
    public boolean supports(JsonNode payload) {
        return payload.has("alerts") && payload.get("alerts").isArray() && payload.has("version");
    }

    @Override
    public List<Parsed> parse(JsonNode payload) {
        List<Parsed> out = new ArrayList<>();
        JsonNode alerts = payload.get("alerts");
        for (int i = 0; i < alerts.size(); i++) {
            out.add(parseOne(i, alerts.get(i)));
        }
        return out;
    }

    private Parsed parseOne(int index, JsonNode a) {
        Map<String, String> labels = strings(a.path("labels"));
        Map<String, String> annotations = strings(a.path("annotations"));
        String service = labels.getOrDefault("service", labels.get("job"));
        String metric = labels.getOrDefault("metric", annotations.get("metric"));
        String name = labels.get("alertname");
        if (name == null || service == null || metric == null) {
            return Parsed.rejected(index, "alert needs alertname, service (or job) and metric labels");
        }
        Instant startsAt = null;
        try {
            if (a.hasNonNull("startsAt")) {
                startsAt = Instant.parse(a.get("startsAt").asText());
            }
        } catch (DateTimeParseException e) {
            return Parsed.rejected(index, "startsAt is not an ISO-8601 instant");
        }
        String summary = annotations.getOrDefault("summary", annotations.getOrDefault("description", ""));
        CanonicalAlert alert = new CanonicalAlert(name, service, metric, summary, labels, startsAt);
        Set<ConstraintViolation<CanonicalAlert>> violations = validator.validate(alert);
        if (!violations.isEmpty()) {
            return Parsed.rejected(index, violations.stream().map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted().collect(Collectors.joining("; ")));
        }
        boolean resolved = "resolved".equalsIgnoreCase(a.path("status").asText());
        return Parsed.ok(index, new NormalizedAlert(alert, Severities.fromLabel(labels.get("severity")), resolved, a.toString()));
    }

    private static Map<String, String> strings(JsonNode node) {
        Map<String, String> out = new TreeMap<>();
        node.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asText()));
        return out;
    }
}
