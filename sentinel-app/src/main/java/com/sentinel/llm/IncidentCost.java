package com.sentinel.llm;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Tokens and cost of one incident, per agent and in total. */
@Component
public class IncidentCost {

    public record ByAgent(String agent, String model, int calls, long promptTokens, long completionTokens, BigDecimal costUsd) {
    }

    public record Summary(int calls, long promptTokens, long completionTokens, BigDecimal costUsd, List<ByAgent> byAgent) {
    }

    private final JdbcClient jdbc;

    public IncidentCost(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Summary of(UUID incidentId) {
        List<ByAgent> rows = jdbc.sql("""
                        select agent, model, count(*) as calls, sum(prompt_tokens) as p, sum(completion_tokens) as c, sum(cost_usd) as cost
                        from llm_usage where incident_id = :id group by agent, model order by min(at)""")
                .param("id", incidentId)
                .query((rs, n) -> new ByAgent(rs.getString("agent"), rs.getString("model"), rs.getInt("calls"),
                        rs.getLong("p"), rs.getLong("c"), rs.getBigDecimal("cost")))
                .list();
        return new Summary(rows.stream().mapToInt(ByAgent::calls).sum(),
                rows.stream().mapToLong(ByAgent::promptTokens).sum(),
                rows.stream().mapToLong(ByAgent::completionTokens).sum(),
                rows.stream().map(ByAgent::costUsd).reduce(BigDecimal.ZERO, BigDecimal::add), rows);
    }
}
