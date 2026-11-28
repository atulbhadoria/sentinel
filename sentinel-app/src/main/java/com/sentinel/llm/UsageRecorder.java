package com.sentinel.llm;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Records tokens and cost of every model call, attributed to the incident whose step is running on
 * this thread (set by the orchestrator around each step) and to the calling agent. Also exported
 * as Prometheus counters.
 */
@Component
public class UsageRecorder {

    private static final ThreadLocal<UUID> CURRENT_INCIDENT = new ThreadLocal<>();

    private final JdbcClient jdbc;
    private final LlmProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    public UsageRecorder(JdbcClient jdbc, LlmProperties properties, MeterRegistry meters, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
    }

    public <T> T forIncident(UUID incidentId, Supplier<T> work) {
        UUID previous = CURRENT_INCIDENT.get();
        CURRENT_INCIDENT.set(incidentId);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT_INCIDENT.remove();
            } else {
                CURRENT_INCIDENT.set(previous);
            }
        }
    }

    public void record(String agent, String model, int promptTokens, int completionTokens) {
        double cost = properties.cost(model, promptTokens, completionTokens);
        jdbc.sql("""
                        insert into llm_usage (incident_id, agent, model, prompt_tokens, completion_tokens, cost_usd, at)
                        values (:incident, :agent, :model, :prompt, :completion, :cost, :at)""")
                .param("incident", CURRENT_INCIDENT.get()).param("agent", agent).param("model", model)
                .param("prompt", promptTokens).param("completion", completionTokens).param("cost", cost)
                .param("at", Timestamp.from(clock.instant()))
                .update();
        Counter.builder("sentinel_llm_tokens").tag("agent", agent).tag("model", model).tag("type", "prompt")
                .register(meters).increment(promptTokens);
        Counter.builder("sentinel_llm_tokens").tag("agent", agent).tag("model", model).tag("type", "completion")
                .register(meters).increment(completionTokens);
        Counter.builder("sentinel_llm_cost_usd").tag("agent", agent).tag("model", model).register(meters).increment(cost);
    }
}
