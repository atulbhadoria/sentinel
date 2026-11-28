package com.sentinel.intake;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Sentinel's own schema: one canonical alert object, or {@code {"alerts": [...]}} of them.
 * Optional {@code "status": "resolved"} per alert.
 */
@Component
class GenericAdapter implements AlertAdapter {

    private final ObjectMapper mapper;
    private final Validator validator;

    GenericAdapter(ObjectMapper mapper, Validator validator) {
        this.mapper = mapper;
        this.validator = validator;
    }

    @Override
    public AlertSource source() {
        return AlertSource.GENERIC;
    }

    @Override
    public boolean supports(JsonNode payload) {
        return payload.has("alertName") || (payload.has("alerts") && payload.get("alerts").isArray());
    }

    @Override
    public List<Parsed> parse(JsonNode payload) {
        List<JsonNode> items = new ArrayList<>();
        if (payload.has("alerts")) {
            payload.get("alerts").forEach(items::add);
        } else {
            items.add(payload);
        }
        List<Parsed> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            JsonNode item = items.get(i);
            CanonicalAlert alert;
            try {
                alert = mapper.treeToValue(item, CanonicalAlert.class);
            } catch (Exception e) {
                out.add(Parsed.rejected(i, "not a valid alert object"));
                continue;
            }
            Set<ConstraintViolation<CanonicalAlert>> violations = validator.validate(alert);
            if (!violations.isEmpty()) {
                out.add(Parsed.rejected(i, violations.stream().map(v -> v.getPropertyPath() + " " + v.getMessage())
                        .sorted().collect(Collectors.joining("; "))));
                continue;
            }
            boolean resolved = "resolved".equalsIgnoreCase(item.path("status").asText());
            out.add(Parsed.ok(i, new NormalizedAlert(alert, Severities.fromLabel(alert.labels().get("severity")),
                    resolved, item.toString())));
        }
        return out;
    }
}
