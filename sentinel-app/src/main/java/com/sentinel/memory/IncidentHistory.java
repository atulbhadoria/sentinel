package com.sentinel.memory;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Long-term memory: what Sentinel concluded about earlier incidents on the same service. Combined
 * with postmortems in the runbook index (searchRunbooks), it lets agents notice repeats.
 * Short-term memory is the incident's own checkpoints, see {@link IncidentContext}.
 */
@Component
public class IncidentHistory {

    static final Duration LOOKBACK = Duration.ofDays(90);
    static final int LIMIT = 5;

    private final JdbcClient jdbc;
    private final Clock clock;

    public IncidentHistory(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Most recent diagnosed incidents for the service, newest first, excluding {@code current}. */
    public List<PastIncident> recent(String service, UUID current) {
        return jdbc.sql("""
                        select id, created_at, canonical->>'alertName' as alert_name, status,
                               hypothesis->>'rootCause' as root_cause, plan->>'summary' as plan_summary
                        from incidents
                        where canonical->>'service' = :service and id <> :current
                          and hypothesis is not null and created_at > :since
                        order by created_at desc limit :limit""")
                .param("service", service).param("current", current)
                .param("since", Timestamp.from(clock.instant().minus(LOOKBACK))).param("limit", LIMIT)
                .query((rs, n) -> new PastIncident(rs.getObject("id", UUID.class), rs.getTimestamp("created_at").toInstant(),
                        rs.getString("alert_name"), rs.getString("status"), rs.getString("root_cause"), rs.getString("plan_summary")))
                .list();
    }
}
