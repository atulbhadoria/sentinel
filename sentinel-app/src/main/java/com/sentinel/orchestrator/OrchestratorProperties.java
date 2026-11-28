package com.sentinel.orchestrator;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param enabled      whether workers start and pick up incidents (off in tests that drive steps directly)
 * @param maxAttempts  failed attempts at one step before the incident is escalated to a human
 * @param retryDelay   delay before retrying a failed step, multiplied by the attempt number
 * @param maxRevisions how many times the planner revises after a REVISE critique
 */
@Validated
@ConfigurationProperties("sentinel.orchestrator")
public record OrchestratorProperties(boolean enabled, @Min(1) @Max(10) int maxAttempts, Duration retryDelay,
                                     @Min(0) @Max(3) int maxRevisions) {
}
