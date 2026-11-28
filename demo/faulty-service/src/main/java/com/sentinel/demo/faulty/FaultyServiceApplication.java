package com.sentinel.demo.faulty;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * A toy "checkout" service for Sentinel's demo. It serves simulated checkout traffic through a
 * small database connection pool, exposes real Prometheus metrics, logs and deployment history,
 * and can be broken on purpose: deploying release v2.14.0 adds a slow query that exhausts the pool.
 * Admin endpoints (restart, scale, rollback, cache, flags) are what Sentinel's action server calls.
 */
@SpringBootApplication
@EnableScheduling
public class FaultyServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(FaultyServiceApplication.class, args);
    }
}
