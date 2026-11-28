package com.sentinel.intake;

import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Severity;

/** A canonical alert plus what the source said about it. */
record NormalizedAlert(CanonicalAlert alert, Severity reportedSeverity, boolean resolved, String rawJson) {
}
