package com.sentinel.orchestrator;

import com.sentinel.intake.IncidentQueue;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Starts the workers and resumes every unfinished investigation, so nothing is lost when the
 * process restarts mid-incident.
 */
@Component
@ConditionalOnProperty(name = "sentinel.orchestrator.enabled", havingValue = "true", matchIfMissing = true)
class OrchestratorStarter {

    private static final Logger log = LoggerFactory.getLogger(OrchestratorStarter.class);

    private final IncidentQueue queue;
    private final IncidentWorkflow workflow;
    private final IncidentRepository incidents;

    OrchestratorStarter(IncidentQueue queue, IncidentWorkflow workflow, IncidentRepository incidents) {
        this.queue = queue;
        this.workflow = workflow;
        this.incidents = incidents;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        queue.consume(workflow::process);
        List<UUID> resumable = incidents.findResumable();
        resumable.forEach(queue::enqueue);
        if (!resumable.isEmpty()) {
            log.info("resuming {} unfinished incidents", resumable.size());
        }
    }
}
