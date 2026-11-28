package com.sentinel.observability;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.AuditEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Writes audit entries as one JSON line each to the {@code sentinel.audit} logger. */
@Component
public class LoggingAuditLog implements AuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("sentinel.audit");

    private final ObjectMapper mapper;

    public LoggingAuditLog(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void record(AuditEntry entry) {
        try {
            AUDIT.info(mapper.writeValueAsString(entry));
        } catch (JsonProcessingException e) {
            // Losing an audit entry silently is not acceptable: fail the operation instead.
            throw new IllegalStateException("cannot write audit entry", e);
        }
    }
}
