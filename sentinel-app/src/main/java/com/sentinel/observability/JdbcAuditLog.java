package com.sentinel.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.AuditEntry;
import java.sql.Timestamp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Writes audit entries to the append-only {@code audit_log} table (a trigger refuses updates and
 * deletes) and mirrors each as a JSON line on the {@code sentinel.audit} logger. Called inside the
 * caller's transaction, so an audited decision and its audit row commit or roll back together.
 */
@Component
public class JdbcAuditLog implements AuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("sentinel.audit");

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public JdbcAuditLog(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public void record(AuditEntry e) {
        jdbc.sql("""
                        insert into audit_log (id, incident_id, actor, what, at, why, before_state, after_state)
                        values (:id, :incident, :actor, :what, :at, :why, :before, :after)""")
                .param("id", e.id()).param("incident", e.incidentId()).param("actor", e.actor()).param("what", e.what())
                .param("at", Timestamp.from(e.when())).param("why", nz(e.why())).param("before", nz(e.before()))
                .param("after", nz(e.after()))
                .update();
        try {
            AUDIT.info(mapper.writeValueAsString(e));
        } catch (JsonProcessingException ex) {
            AUDIT.warn("audit entry {} written to the database but could not be logged", e.id());
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
