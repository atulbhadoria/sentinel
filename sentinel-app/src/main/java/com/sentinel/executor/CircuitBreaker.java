package com.sentinel.executor;

import java.time.Clock;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * Opens after {@code breakerThreshold} consecutive action failures across incidents. While open,
 * the executor escalates incidents to a human instead of acting: if the actions themselves keep
 * failing, more automation is the wrong answer.
 */
@Component
public class CircuitBreaker {

    private final ExecutorProperties properties;
    private final Clock clock;
    private int consecutiveFailures;
    private Instant openUntil = Instant.EPOCH;

    public CircuitBreaker(ExecutorProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public synchronized boolean isOpen() {
        return clock.instant().isBefore(openUntil);
    }

    public synchronized void success() {
        consecutiveFailures = 0;
    }

    public synchronized void failure() {
        if (++consecutiveFailures >= properties.breakerThreshold()) {
            openUntil = clock.instant().plus(properties.breakerCooldown());
            consecutiveFailures = 0;
        }
    }

    public synchronized Instant openUntil() {
        return openUntil;
    }
}
