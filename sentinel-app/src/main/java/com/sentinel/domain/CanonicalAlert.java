package com.sentinel.domain;

import com.sentinel.common.Identifiers;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.Map;

/**
 * Vendor-neutral alert fields that every intake adapter normalizes to.
 *
 * <p>Everything here except {@code service} and {@code metric} is free text from an external
 * system and is treated as untrusted when shown to an agent.
 */
public record CanonicalAlert(
        @NotBlank String alertName,
        @NotBlank @Pattern(regexp = Identifiers.SERVICE) String service,
        @NotBlank @Pattern(regexp = Identifiers.METRIC) String metric,
        String summary,
        Map<String, String> labels,
        Instant startsAt) {

    public CanonicalAlert {
        labels = labels == null ? Map.of() : Map.copyOf(labels);
    }
}
