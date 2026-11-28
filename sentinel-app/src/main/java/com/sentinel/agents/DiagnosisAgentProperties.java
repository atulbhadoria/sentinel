package com.sentinel.agents;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Tuning for the DiagnosisAgent.
 *
 * @param model        model id passed to the configured provider; blank uses the provider default
 * @param temperature  sampling temperature; null leaves it to the provider (some models reject 0)
 * @param maxToolCalls hard cap on tool calls per diagnosis
 * @param maxRounds    hard cap on model round-trips that request tools
 */
@Validated
@ConfigurationProperties("sentinel.agents.diagnosis")
public record DiagnosisAgentProperties(
        String model,
        Double temperature,
        @Min(1) @Max(50) int maxToolCalls,
        @Min(1) @Max(20) int maxRounds) {
}
