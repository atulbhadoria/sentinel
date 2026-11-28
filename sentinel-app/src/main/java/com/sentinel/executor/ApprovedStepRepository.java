package com.sentinel.executor;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.ActionType;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Execution state of approved steps. Marking a step executed also clears its approval token (single use). */
@Repository
public class ApprovedStepRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public ApprovedStepRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public List<ApprovedStep> forPlan(UUID incidentId, UUID planId) {
        return jdbc.sql("select * from approved_actions where incident_id = :i and plan_id = :p order by step")
                .param("i", incidentId).param("p", planId)
                .query((rs, n) -> {
                    Timestamp executed = rs.getTimestamp("executed_at");
                    Map<String, Object> params;
                    try {
                        params = mapper.readValue(rs.getString("parameters"), new TypeReference<>() { });
                    } catch (Exception e) {
                        throw new IllegalStateException("corrupt parameters for step " + rs.getInt("step"), e);
                    }
                    return new ApprovedStep(incidentId, planId, rs.getInt("step"), ActionType.valueOf(rs.getString("action")),
                            params, rs.getString("idempotency_key"), rs.getInt("blast_radius"), rs.getString("approval_token"),
                            rs.getTimestamp("expires_at").toInstant(), rs.getString("status"), rs.getString("result"),
                            executed == null ? null : executed.toInstant());
                })
                .list();
    }

    public void markExecuted(ApprovedStep step, String result, Instant at) {
        mark(step, "EXECUTED", result, at);
    }

    public void markFailed(ApprovedStep step, String result, Instant at) {
        mark(step, "FAILED", result, at);
    }

    public void markSkipped(ApprovedStep step, String result, Instant at) {
        mark(step, "SKIPPED", result, at);
    }

    private void mark(ApprovedStep step, String status, String result, Instant at) {
        jdbc.sql("""
                        update approved_actions set status = :status, result = :result, executed_at = :at, approval_token = null
                        where incident_id = :i and plan_id = :p and step = :s""")
                .param("status", status).param("result", result).param("at", Timestamp.from(at))
                .param("i", step.incidentId()).param("p", step.planId()).param("s", step.step())
                .update();
    }
}
