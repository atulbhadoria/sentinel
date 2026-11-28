package com.sentinel.intake;

import com.sentinel.domain.Severity;
import java.util.Locale;

/** Maps common severity labels to Sentinel's scale. Triage may revise it. */
final class Severities {

    private Severities() {
    }

    static Severity fromLabel(String label) {
        if (label == null) {
            return null;
        }
        return switch (label.toLowerCase(Locale.ROOT).strip()) {
            case "critical", "sev1", "page", "p1" -> Severity.SEV1;
            case "high", "error", "major", "sev2", "p2" -> Severity.SEV2;
            case "warning", "warn", "minor", "sev3", "p3" -> Severity.SEV3;
            case "info", "low", "sev4", "p4" -> Severity.SEV4;
            default -> null;
        };
    }
}
