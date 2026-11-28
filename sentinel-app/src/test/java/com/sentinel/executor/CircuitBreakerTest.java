package com.sentinel.executor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CircuitBreakerTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-11-28T12:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    private final CircuitBreaker breaker = new CircuitBreaker(new ExecutorProperties("live", 4, Duration.ZERO,
            Duration.ofSeconds(1), Duration.ofMinutes(5), 3, Duration.ofMinutes(5)), clock);

    @Test
    void opensAfterConsecutiveFailuresAndClosesAfterTheCooldown() {
        breaker.failure();
        breaker.failure();
        assertThat(breaker.isOpen()).isFalse();
        breaker.failure();
        assertThat(breaker.isOpen()).isTrue();

        now.set(now.get().plus(Duration.ofMinutes(5)));
        assertThat(breaker.isOpen()).isFalse();
    }

    @Test
    void aSuccessResetsTheCount() {
        breaker.failure();
        breaker.failure();
        breaker.success();
        breaker.failure();
        assertThat(breaker.isOpen()).isFalse();
    }
}
