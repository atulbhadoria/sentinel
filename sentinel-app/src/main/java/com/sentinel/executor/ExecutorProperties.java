package com.sentinel.executor;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param mode             {@code live} acts after approval; {@code dry-run} describes every step and changes nothing
 * @param maxBlastRadius   most instances one incident's plan may touch in total
 * @param verifyDelay      wait after the last step before judging whether the incident resolved
 * @param verifyInterval   how often to re-check while verifying
 * @param verifyTimeout    give up verifying after this long and compensate or escalate
 * @param breakerThreshold consecutive action failures (across incidents) that open the circuit breaker
 * @param breakerCooldown  how long the breaker stays open; meanwhile incidents escalate instead of acting
 */
@Validated
@ConfigurationProperties("sentinel.executor")
public record ExecutorProperties(@NotNull String mode, @Min(1) int maxBlastRadius, @NotNull Duration verifyDelay,
                                 @NotNull Duration verifyInterval, @NotNull Duration verifyTimeout,
                                 @Min(1) int breakerThreshold, @NotNull Duration breakerCooldown) {

    public boolean dryRunOnly() {
        return "dry-run".equalsIgnoreCase(mode);
    }
}
