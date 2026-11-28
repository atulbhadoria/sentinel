package com.sentinel.tools.readonly;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

/** Wires the read-only tools. In Slice 1 both tools read from the stub telemetry fixture. */
@Configuration(proxyBeanMethods = false)
public class ReadOnlyToolsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    StubTelemetry stubTelemetry(@Value("${sentinel.stubs.telemetry:classpath:stubs/telemetry.json}") Resource fixture,
                                ObjectMapper mapper) {
        return StubTelemetry.load(fixture, mapper);
    }

    @Bean
    MetricsSource metricsSource(StubTelemetry telemetry, Clock clock) {
        return new StubMetricsSource(telemetry, clock);
    }

    @Bean
    LogSource logSource(StubTelemetry telemetry, Clock clock) {
        return new StubLogSource(telemetry, clock);
    }

    @Bean
    MetricsTool metricsTool(MetricsSource source, ObjectMapper mapper) {
        return new MetricsTool(source, mapper);
    }

    @Bean
    LogsTool logsTool(LogSource source, ObjectMapper mapper) {
        return new LogsTool(source, mapper);
    }
}
