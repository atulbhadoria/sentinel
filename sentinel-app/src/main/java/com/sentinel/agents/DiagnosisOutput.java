package com.sentinel.agents;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.sentinel.domain.Evidence;
import java.util.List;

/** The JSON shape the DiagnosisAgent's model must return. Tool calls are recorded by Sentinel, not reported by the model. */
record DiagnosisOutput(
        @JsonPropertyDescription("One or two sentences naming the specific root cause and its mechanism")
        String rootCause,
        @JsonPropertyDescription("Confidence in the root cause, from 0.0 to 1.0")
        double confidence,
        @JsonPropertyDescription("Observations supporting the root cause; tool must be a tool you actually called")
        List<Evidence> evidence) {
}
