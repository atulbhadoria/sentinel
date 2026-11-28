package com.sentinel.agents;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Model and limits for one agent.
 *
 * @param model        model id for the configured provider; blank uses the provider default
 * @param temperature  sampling temperature; null leaves it to the provider (some models reject 0)
 * @param maxToolCalls hard cap on tool calls per run
 * @param maxRounds    hard cap on model round-trips that request tools
 */
public record AgentSettings(
        String model,
        Double temperature,
        @Min(0) @Max(50) int maxToolCalls,
        @Min(0) @Max(20) int maxRounds) {
}
