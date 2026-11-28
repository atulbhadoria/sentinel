package com.sentinel.mcp.actions;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Stand-in ticket system: records tickets to the log. A real tracker integration replaces it. */
public class TicketLog {

    private static final Logger log = LoggerFactory.getLogger("sentinel.tickets");

    public TargetResponse open(String summary, String details) {
        String id = "TICKET-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        log.info("{} opened: {} | {}", id, summary, details);
        return new TargetResponse(201, "{\"ticketId\":\"" + id + "\"}");
    }
}
